package io.game4.pocket;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.java_websocket.client.WebSocketClient;
import org.json.JSONObject;

final class OnlineRoom implements Closeable {
    // Colyseus 0.18 uses a one-byte opcode and a fixint for these room message types.
    private static final byte JOIN_ROOM = 10, ERROR = 11, LEAVE_ROOM = 12, ROOM_DATA_BYTES = 17;
    private static final byte INPUT = 1, CHAT = 2, READY = 4, PEER_LEFT = 5;
    static final int DEFAULT_INPUT_TIMEOUT_MS = 5000, MIN_INPUT_TIMEOUT_MS = 1000, MAX_INPUT_TIMEOUT_MS = 60000;
    static final String INPUT_TIMEOUT_EXTRA = "inputTimeoutMs";
    private static final int CONNECT_TIMEOUT_MS = 10000, STALL_NOTICE_MS = 250, INPUT_DELAY_FRAMES = 4;
    private static final byte[] END = new byte[0];
    final boolean host;
    final String endpoint;
    final int inputTimeoutMs;
    private final Consumer<String> chat;
    private final Consumer<String> status;
    private final ArrayBlockingQueue<byte[]> inputs = new ArrayBlockingQueue<>(64);
    private final CountDownLatch joined = new CountDownLatch(1);
    private final CountDownLatch peerReady = new CountDownLatch(1);
    private final ExecutorService network = Executors.newSingleThreadExecutor(r -> new Thread(r, "Game4 online room"));
    private final RoomInputs inputWindow = new RoomInputs(INPUT_DELAY_FRAMES);
    private WebSocketClient socket;
    private HttpURLConnection request;
    private volatile IOException failure;
    private volatile boolean closed;

    OnlineRoom(boolean host, String endpoint, int inputTimeoutMs, Consumer<String> chat, Consumer<String> status) {
        this.host = host;
        this.endpoint = endpoint;
        this.inputTimeoutMs = inputTimeoutMs;
        this.chat = chat;
        this.status = status;
    }

    static boolean validInputTimeout(int millis) {
        return millis >= MIN_INPUT_TIMEOUT_MS && millis <= MAX_INPUT_TIMEOUT_MS;
    }

    void connect(String roomId, String rom, String core, String driver, Consumer<String> created) throws Exception {
        if (!validEndpoint(endpoint) || (!host && !validRoomId(roomId))) {
            throw new IOException("服务器地址或房间号无效");
        }
        JSONObject game = new JSONObject().put("rom", rom).put("core", core).put("driver", driver);
        JSONObject seat = reserve(game, host ? "create/game4" : "joinById/" + roomId);
        String reservedRoom = seat.getString("roomId");
        String process = seat.getString("processId"), session = seat.getString("sessionId");
        if (!validRoomId(reservedRoom) || (!host && !reservedRoom.equals(roomId)) ||
                !validIdentifier(process) || !validIdentifier(session)) {
            throw new IOException("服务器返回的房间凭据无效");
        }
        URI base = URI.create(endpoint);
        String address = seat.optString("publicAddress", base.getRawAuthority());
        String origin = base.getScheme() + "://" + address;
        if (!validEndpoint(origin) || URI.create(origin).getRawPath().length() != 0) {
            throw new IOException("服务器返回的节点地址无效");
        }
        String scheme = "https".equalsIgnoreCase(base.getScheme()) ? "wss" : "ws";
        URI uri = URI.create(scheme + "://" + address + "/" + process + "/" + reservedRoom + "?sessionId=" + session);
        WebSocketClient client = createSocket(uri);
        synchronized (this) {
            checkAvailable();
            socket = client;
            client.connect();
        }
        waitFor(joined, 15, "连接房间超时");
        if (host) created.accept(reservedRoom);
        waitFor(peerReady, host ? 300 : 15, "等待玩家加入超时");
    }

    private JSONObject reserve(JSONObject game, String route) throws Exception {
        URI base = URI.create(endpoint);
        HttpURLConnection http = (HttpURLConnection) base.resolve("/matchmake/" + route).toURL().openConnection();
        synchronized (this) {
            checkAvailable();
            request = http;
        }
        try {
            http.setConnectTimeout(CONNECT_TIMEOUT_MS);
            http.setReadTimeout(CONNECT_TIMEOUT_MS);
            http.setInstanceFollowRedirects(false);
            http.setRequestMethod("POST");
            http.setRequestProperty("Content-Type", "application/json");
            http.setRequestProperty("Accept", "application/json");
            http.setDoOutput(true);
            byte[] body = game.toString().getBytes(StandardCharsets.UTF_8);
            http.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = http.getOutputStream()) { out.write(body); }
            int status = http.getResponseCode();
            if (status < 200 || status >= 300) {
                if (!host && status >= 400 && status < 500) throw new IOException("房间不存在、已满或已结束");
                throw new IOException("服务器拒绝房间请求（HTTP " + status + "）");
            }
            try (InputStream in = http.getInputStream()) {
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                byte[] buffer = new byte[1024];
                for (int count; (count = in.read(buffer)) != -1;) {
                    if (response.size() + count > 8192) throw new IOException("服务器响应过长");
                    response.write(buffer, 0, count);
                }
                JSONObject result = new JSONObject(response.toString("UTF-8"));
                if (result.has("error")) throw new IOException("房间不存在、已满或已结束");
                return result;
            }
        } finally {
            synchronized (this) { request = null; }
            http.disconnect();
        }
    }

    static boolean validEndpoint(String endpoint) {
        try {
            URI uri = URI.create(endpoint.trim());
            String scheme = uri.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null
                    && uri.getFragment() == null && (uri.getPort() == -1 || (uri.getPort() > 0 && uri.getPort() <= 65535))
                    && (uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()));
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean validRoomId(String id) { return id != null && id.matches("[A-Za-z0-9_-]{24}"); }
    private static boolean validIdentifier(String id) { return id.matches("[A-Za-z0-9_-]{1,128}"); }

    private WebSocketClient createSocket(URI uri) {
        return new WebSocketClient(uri, new org.java_websocket.drafts.Draft_6455(), null, CONNECT_TIMEOUT_MS) {
            @Override public void onOpen(org.java_websocket.handshake.ServerHandshake handshake) {}
            @Override public void onMessage(String message) { fail(new IOException("无效的服务器消息")); }
            @Override public void onMessage(ByteBuffer data) {
                if (!data.hasRemaining()) return;
                switch (data.get()) {
                    case JOIN_ROOM:
                        send(new byte[] { JOIN_ROOM });
                        joined.countDown();
                        break;
                    case ROOM_DATA_BYTES:
                        receive(data);
                        break;
                    case ERROR:
                        int marker = data.hasRemaining() ? data.get() & 255 : 0;
                        int code = marker == 0xcd && data.remaining() >= 2
                                ? (data.get() & 255) | ((data.get() & 255) << 8) : 0;
                        fail(new IOException(code == 4216 ? "双方需要使用相同的游戏 ROM、模拟器核心和街机游戏"
                                : "服务器拒绝加入房间"));
                        break;
                    case LEAVE_ROOM:
                        fail(new IOException("服务器已关闭房间"));
                        break;
                    default:
                        break;
                }
            }
            @Override public void onClose(int code, String reason, boolean remote) {
                fail(new IOException("与服务器的连接已断开"));
            }
            @Override public void onError(Exception e) {
                fail(new IOException("连接联机服务器失败", e));
            }
        };
    }

    private void receive(ByteBuffer message) {
        if (!message.hasRemaining()) return;
        int type = message.get();
        int size = message.remaining();
        if (type == READY && size == 0) {
            peerReady.countDown();
        } else if (type == PEER_LEFT && size == 0) {
            fail(new IOException("对方已离开房间"));
        } else if (type == INPUT && size == 12) {
            byte[] data = new byte[size];
            message.get(data);
            if (!inputs.offer(data)) fail(new IOException("联机输入缓冲已满"));
        } else if (type == CHAT && size > 0 && size <= 1200) {
            chat.accept(StandardCharsets.UTF_8.decode(message).toString());
        } else {
            fail(new IOException("无效的服务器消息"));
        }
    }

    private synchronized void fail(IOException error) {
        if (closed || failure != null) return;
        failure = error;
        inputs.clear();
        inputs.offer(END);
        joined.countDown();
        peerReady.countDown();
    }

    private void checkAvailable() throws IOException {
        if (failure != null) throw failure;
        if (closed) throw new IOException("房间已关闭");
    }

    private void waitFor(CountDownLatch latch, int seconds, String timeout) throws Exception {
        if (!latch.await(seconds, TimeUnit.SECONDS)) throw new IOException(timeout);
        checkAvailable();
    }

    long exchange(int local) throws IOException {
        long sequence = inputWindow.queue(local);
        byte[] packet = ByteBuffer.allocate(12).putLong(sequence).putInt(local).array();
        send(INPUT, packet);
        if (!inputWindow.canReceive()) return RoomInputs.WARMING_UP;
        try {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(inputTimeoutMs);
            byte[] received = inputs.poll(STALL_NOTICE_MS, TimeUnit.MILLISECONDS);
            boolean stalled = received == null;
            if (stalled) {
                checkAvailable();
                status.accept("联机延迟，正在等待对方输入…");
                received = inputs.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            }
            checkAvailable();
            if (received == null) throw new IOException("等待对方输入超时（" + inputTimeoutMs + " 毫秒）");
            ByteBuffer data = ByteBuffer.wrap(received);
            long pair = inputWindow.receive(data.getLong(), data.getInt());
            if (stalled) status.accept("");
            return pair;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("联机等待已取消", e);
        }
    }

    void run(Runnable task) {
        try { network.execute(task); }
        catch (RejectedExecutionException e) { if (!closed) throw e; }
    }

    void sendChat(String message) throws IOException {
        String trimmed = message.trim();
        if (trimmed.isEmpty() || trimmed.length() > 300) throw new IOException("消息需为 1 到 300 个字符");
        send(CHAT, trimmed.getBytes(StandardCharsets.UTF_8));
    }

    private synchronized void send(byte type, byte[] payload) throws IOException {
        checkAvailable();
        if (socket == null || !socket.isOpen()) throw new IOException("与服务器的连接已断开");
        byte[] frame = ByteBuffer.allocate(2 + payload.length).put(ROOM_DATA_BYTES).put(type).put(payload).array();
        try { socket.send(frame); }
        catch (RuntimeException e) { throw new IOException("发送房间消息失败", e); }
    }

    @Override public void close() {
        WebSocketClient client;
        HttpURLConnection http;
        synchronized (this) {
            if (closed) return;
            if (socket != null && socket.isOpen()) socket.send(new byte[] { LEAVE_ROOM });
            closed = true;
            client = socket;
            http = request;
        }
        joined.countDown();
        peerReady.countDown();
        network.shutdownNow();
        if (client != null) client.close();
        if (http != null) http.disconnect();
    }
}
