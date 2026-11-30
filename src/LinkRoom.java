package io.game4.pocket;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ProtocolException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.concurrent.CancellationException;

final class LinkRoom implements Closeable {
    static final String HOST = "host", JOIN = "join";
    static final int PORT = 41724, PAUSED = 1 << 16;
    private static final int VERSION = 0x47340002, TIMEOUT_MS = 5000, RECOVERY_MS = 30000;
    private static final int TRANSFER_VERSION = 0x47340003, KEYED_VERSION = 0x47340004;
    private static final int TRANSFER_IDLE_MS = 30000, LOCAL_WORK_MS = 180000;
    private static final int OK = 0, BAD_VERSION = 1, BAD_CODE = 2, BAD_GAME = 3;
    private static final UUID BLUETOOTH_SERVICE = UUID.fromString("cbc2f532-5cd4-4916-8b47-7d9de1141724");
    final boolean host;
    private final InetAddress address;
    private final BluetoothAdapter bluetooth;
    private final String deviceAddress;
    private final int code;
    private final String key;
    private final ExecutorService network = Executors.newSingleThreadExecutor(r -> new Thread(r, "Game4 link"));
    private final ScheduledThreadPoolExecutor timeouts;
    private Closeable listener;
    private Closeable socket;
    private boolean closed;
    private DataInputStream in;
    private DataOutputStream out;
    private final RoomInputs inputs = new RoomInputs();
    private long session;
    private boolean established;
    private byte[] romHash, coreHash;
    private String gameDriver;
    private long ioDeadline, recoverUntil;
    private Consumer<String> status;

    LinkRoom(boolean host, InetAddress address, BluetoothAdapter bluetooth, String deviceAddress, int code) {
        this(host, address, bluetooth, deviceAddress, code, null);
    }

    LinkRoom(boolean host, InetAddress address, BluetoothAdapter bluetooth, String deviceAddress, int code, String key) {
        this.host = host;
        this.address = address;
        this.bluetooth = bluetooth;
        this.deviceAddress = deviceAddress;
        this.code = host ? 100000 + new SecureRandom().nextInt(900000) : code;
        byte[] secret = new byte[16];
        if (host) new SecureRandom().nextBytes(secret);
        this.key = host ? GameTransfer.hex(secret) : key;
        timeouts = new ScheduledThreadPoolExecutor(1, r -> new Thread(r, "Game4 link timeout"));
        timeouts.setRemoveOnCancelPolicy(true);
        timeouts.scheduleWithFixedDelay(this::checkDeadline, 500, 500, TimeUnit.MILLISECONDS);
    }

    static boolean supports(String platform) {
        return platform.equals("nes") || platform.equals("snes") || platform.equals("md") || platform.equals("arcade");
    }

    static InetAddress ipv4(String value) {
        if (value == null) return null;
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] bytes = new byte[4];
        for (int i = 0; i < bytes.length; i++) {
            if (!parts[i].matches("[0-9]{1,3}")) return null;
            int octet = Integer.parseInt(parts[i]);
            if (octet > 255) return null;
            bytes[i] = (byte)octet;
        }
        try {
            InetAddress parsed = InetAddress.getByAddress(bytes);
            return isLanAddress(parsed) ? parsed : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isLanAddress(InetAddress ip) {
        return ip instanceof Inet4Address && (ip.isSiteLocalAddress() || ip.isLinkLocalAddress() || ip.isLoopbackAddress());
    }

    static byte[] fingerprint(File file) throws IOException {
        MessageDigest digest = digest();
        byte[] buffer = new byte[64 * 1024];
        try (FileInputStream input = new FileInputStream(file)) {
            for (int count; (count = input.read(buffer)) != -1;) digest.update(buffer, 0, count);
        }
        return digest.digest();
    }

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    boolean usesBluetooth(){return bluetooth!=null;}
    int roomCode(){return code;}
    String roomKey(){return key;}
    interface Waiting { void show(String target,String details); }
    private interface Handshake { boolean exchange() throws IOException; }

    void run(Runnable action) {
        try { network.execute(action); } catch (RejectedExecutionException ignored) {}
    }

    void connect(Context context, byte[] rom, byte[] core, String driver, Waiting waiting,Consumer<String> status) throws IOException {
        connect(context, rom, core, driver, waiting, status, null, null);
    }

    void connect(Context context, byte[] rom, byte[] core, String driver, Waiting waiting, Consumer<String> status,
            GameTransfer.Offer offer, File source) throws IOException {
        romHash = rom;
        coreHash = core;
        gameDriver = driver;
        this.status = status;
        if (host) {
            SecureRandom random = new SecureRandom();
            do { session = random.nextLong(); } while (session == 0);
        }
        connectTransport(context, waiting, status, () -> {
            if (!host) { join(rom, core, driver); return true; }
            int version = in.readInt();
            if (version == TRANSFER_VERSION && offer != null) {
                try { sendGame(offer, source, core, status); }
                catch (IOException e) { status.accept("传输中断，等待对方续传…"); throw e; }
                return false;
            }
            return accept(version, rom, core, driver, offer != null);
        });
        synchronized (this) {
            checkOpen();
            established = true;
        }
    }

    void share(Context context, GameTransfer.Offer offer, File source, Waiting waiting, Consumer<String> status)
            throws IOException {
        connectTransport(context, waiting, status, () -> {
            if (in.readInt() != TRANSFER_VERSION) {
                reject(BAD_VERSION);
                return false;
            }
            try { return sendGame(offer, source, null, status); }
            catch (IOException e) { status.accept("传输中断，等待对方续传…"); throw e; }
        });
    }

    private boolean sendGame(GameTransfer.Offer offer, File source, byte[] core, Consumer<String> status)
            throws IOException {
        if (!checkKey()) { reject(BAD_CODE); return false; }
        out.writeByte(OK);
        out.writeBoolean(core != null);
        offer.write(out);
        if (core != null) out.write(core);
        markIO(LOCAL_WORK_MS);
        out.flush();
        long offset = in.readLong();
        if (offset == -1) return false;
        markIO(TRANSFER_IDLE_MS);
        GameTransfer.send(offer, source, offset, out, transferProgress("正在发送", offer, status, n -> {}));
        markIO(LOCAL_WORK_MS);
        if (in.readUnsignedByte() != OK) return false;
        status.accept(core == null ? "同步完成" : "游戏已就绪，等待对方进入房间…");
        return true;
    }

    org.json.JSONObject fetch(Context context, boolean play, Consumer<String> status) throws IOException {
        org.json.JSONObject[] result = new org.json.JSONObject[1];
        GameTransfer.Offer[] previous = new GameTransfer.Offer[1];
        long[] receivedBytes = {-1};
        long retryUntil = 0, lastRetryBytes = -1;
        while (true) {
            checkOpen();
            try {
                connectTransport(context, null, status, () -> {
                    out.writeInt(TRANSFER_VERSION);
                    writeKey();
                    out.flush();
                    int response = in.readUnsignedByte();
                    if (response != OK) throw new GameTransfer.Failure(response == BAD_CODE
                            ? "二维码已失效，请重新扫码" : "双方需要使用支持游戏同步的版本");
                    boolean roomInvite = in.readBoolean();
                    GameTransfer.Offer offer = GameTransfer.Offer.read(in);
                    if (roomInvite != play || (play && !supports(offer.platform)))
                        throw new GameTransfer.Failure("二维码与对方的房间不匹配");
                    if (previous[0] != null && !previous[0].id().equals(offer.id()))
                        throw new GameTransfer.Failure("对方的游戏已变更，请重新扫码");
                    previous[0] = offer;
                    markIO(LOCAL_WORK_MS);
                    if (play) {
                        byte[] remoteCore = new byte[32];
                        in.readFully(remoteCore);
                        File core = new File(context.getApplicationInfo().nativeLibraryDir,
                                "lib" + Library.CORES[Library.position(offer.platform)] + ".so");
                        if (!MessageDigest.isEqual(remoteCore, fingerprint(core))) {
                            GameTransfer.request(out, -1);
                            throw new GameTransfer.Failure("双方需要使用相同版本的模拟器核心");
                        }
                    }
                    status.accept("正在检查游戏库…");
                    org.json.JSONObject existing = GameTransfer.find(context, offer, () -> {
                        if (isClosed()) throw new CancellationException();
                    });
                    markIO(TRANSFER_IDLE_MS);
                    if (existing != null) {
                        GameTransfer.request(out, offer.size);
                        result[0] = existing;
                    } else {
                        LongConsumer progress = transferProgress("正在下载", offer, status,
                                n -> receivedBytes[0] = Math.max(receivedBytes[0], n));
                        result[0] = GameTransfer.receive(context, offer, in, out, progress, () -> {
                            markIO(LOCAL_WORK_MS);
                            status.accept("正在校验 " + offer.title + "…");
                        });
                    }
                    out.writeByte(OK);
                    out.flush();
                    return true;
                });
                return result[0];
            } catch (GameTransfer.Failure e) {
                throw e;
            } catch (CancellationException e) {
                throw new IOException("同步已取消", e);
            } catch (IOException e) {
                if (previous[0] == null || result[0] != null) {
                    if (result[0] != null && play) return result[0];
                    throw e;
                }
                long now = System.nanoTime();
                if (retryUntil == 0 || receivedBytes[0] > lastRetryBytes) {
                    retryUntil = now + TimeUnit.MILLISECONDS.toNanos(RECOVERY_MS);
                    lastRetryBytes = receivedBytes[0];
                }
                if (now - retryUntil >= 0) throw new IOException("连接已中断，下载进度已保留。请重试或重新扫码", e);
                status.accept("传输中断，正在重连…");
                retryPause();
            }
        }
    }

    private LongConsumer transferProgress(String action, GameTransfer.Offer offer, Consumer<String> status,
            LongConsumer update) {
        return new LongConsumer() {
            private int lastPercent = -1;
            private boolean resumed;

            @Override public void accept(long bytes) {
                markIO(TRANSFER_IDLE_MS);
                update.accept(bytes);
                int percent = (int)(bytes * 100 / offer.size);
                if (lastPercent == -1) resumed = bytes > 0;
                if (percent != lastPercent) {
                    lastPercent = percent;
                    status.accept(action + " " + offer.title + "\n" + percent + "%"
                            + (resumed ? " · 断点续传" : ""));
                }
            }
        };
    }

    private void connectTransport(Context context, Waiting waiting, Consumer<String> status, Handshake handshake)
            throws IOException {
        if (bluetooth != null) {
            connectBluetooth(waiting, status, handshake);
            return;
        }
        if (!host) {
            Socket peer = new Socket();
            setSocket(peer);
            boolean keep = false;
            try {
                peer.connect(new InetSocketAddress(address, PORT), TIMEOUT_MS);
                openStreams(peer);
                keep = exchangeHandshake(handshake);
            } finally { if (!keep) closeQuietly(peer); }
            return;
        }

        try (ServerSocket server = new ServerSocket()) {
            setListener(server);
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(PORT));
            if (waiting != null) {
                String addresses=localAddresses(context);
                waiting.show(addresses.split(" / ",2)[0],"地址 " + addresses + "\n房间码 " + code);
            }
            while (true) {
                Socket peer = server.accept();
                setSocket(peer);
                try {
                    if (isLanAddress(peer.getInetAddress())) {
                        openStreams(peer);
                        if (exchangeHandshake(handshake)) return;
                    }
                } catch (IOException ignored) {
                    // A failed join leaves the room available for the next attempt.
                }
                peer.close();
            }
        }
    }

    private void connectBluetooth(Waiting waiting, Consumer<String> status, Handshake handshake) throws IOException {
        if (!bluetooth.isEnabled()) throw new IOException("蓝牙已关闭");
        if (!host) {
            BluetoothDevice device = bluetooth.getRemoteDevice(deviceAddress);
            boolean needsPairing = device.getBondState() != BluetoothDevice.BOND_BONDED;
            if (needsPairing) status.accept("正在连接房主…\n请确认 Android 的蓝牙配对请求");
            BluetoothSocket peer = device.createRfcommSocketToServiceRecord(BLUETOOTH_SERVICE);
            setSocket(peer);
            ScheduledFuture<?> deadline = timeout(peer, needsPairing ? 60000 : 15000);
            boolean keep = false;
            try {
                try { peer.connect(); }
                catch (IOException e) {
                    throw new IOException(needsPairing ? "蓝牙连接失败，请确认两台设备的配对请求和房主房间"
                            : "无法通过蓝牙连接房主，请确认房间仍在等待", e);
                } finally { deadline.cancel(false); }
                openStreams(peer.getInputStream(), peer.getOutputStream());
                keep = exchangeHandshake(handshake);
            } finally {
                if (!keep) closeQuietly(peer);
            }
            return;
        }
        try (BluetoothServerSocket server = bluetooth.listenUsingRfcommWithServiceRecord("Game4", BLUETOOTH_SERVICE)) {
            setListener(server);
            if (waiting != null) {
                String name=bluetooth.getName();
                waiting.show(name, "设备 " + name + "\n房间码 " + code);
            }
            while (true) {
                BluetoothSocket peer = server.accept();
                setSocket(peer);
                try {
                    openStreams(peer.getInputStream(), peer.getOutputStream());
                    if (exchangeHandshake(handshake)) return;
                } catch (IOException ignored) {
                    // Keep accepting after a failed join.
                }
                closeQuietly(peer);
            }
        }
    }

    private boolean exchangeHandshake(Handshake handshake) throws IOException {
        markIO(TIMEOUT_MS);
        try { return handshake.exchange(); }
        finally { markIO(0); }
    }

    private void writeKey() throws IOException {
        out.writeInt(code);
        out.write(key.getBytes(StandardCharsets.US_ASCII));
    }

    private boolean checkKey() throws IOException {
        if (in.readInt() != code) return false;
        byte[] supplied = new byte[32];
        in.readFully(supplied);
        return MessageDigest.isEqual(supplied, key.getBytes(StandardCharsets.US_ASCII));
    }

    private void reject(int error) throws IOException {
        out.writeByte(error);
        out.flush();
    }

    private void join(byte[] rom, byte[] core, String driver) throws IOException {
        out.writeInt(key == null ? VERSION : KEYED_VERSION);
        if (key == null) out.writeInt(code); else writeKey();
        out.write(rom);
        out.write(core);
        out.writeUTF(driver);
        out.writeLong(established ? session : 0);
        out.flush();
        switch (in.readUnsignedByte()) {
            case OK:
                long token = in.readLong();
                if (token == 0 || (established && token != session)) throw new ProtocolException("原房间已关闭");
                session = token;
                return;
            case BAD_VERSION: throw new IOException("双方的联机版本不同");
            case BAD_CODE: throw new IOException("房间码不正确");
            case BAD_GAME: throw new IOException("双方需要使用相同的游戏 ROM 和模拟器核心");
            default: throw new IOException("无法加入这个房间");
        }
    }

    private boolean accept(int version, byte[] rom, byte[] core, String driver, boolean requireKey) throws IOException {
        int result;
        if (version == KEYED_VERSION) result = checkKey() ? checkPeer(rom, core, driver) : BAD_CODE;
        else if (version == VERSION && !requireKey)
            result = in.readInt() == code ? checkPeer(rom, core, driver) : BAD_CODE;
        else result = BAD_VERSION;
        out.writeByte(result);
        if (result == OK) out.writeLong(session);
        out.flush();
        return result == OK;
    }

    private int checkPeer(byte[] rom, byte[] core, String driver) throws IOException {
        byte[] otherRom = new byte[rom.length], otherCore = new byte[core.length];
        in.readFully(otherRom);
        in.readFully(otherCore);
        String otherDriver = in.readUTF();
        if (in.readLong() != (established ? session : 0)) return BAD_CODE;
        return Arrays.equals(rom, otherRom) && Arrays.equals(core, otherCore) && driver.equals(otherDriver) ? OK : BAD_GAME;
    }

    private void openStreams(Socket peer) throws IOException {
        peer.setTcpNoDelay(true);
        openStreams(peer.getInputStream(), peer.getOutputStream());
    }

    private void openStreams(InputStream input, OutputStream output) {
        in = new DataInputStream(new BufferedInputStream(input));
        out = new DataOutputStream(new BufferedOutputStream(output));
    }

    private synchronized ScheduledFuture<?> timeout(Closeable peer, int millis) throws IOException {
        if (closed) throw new IOException("房间已关闭");
        return timeouts.schedule(() -> closeQuietly(peer), millis, TimeUnit.MILLISECONDS);
    }

    private synchronized void checkDeadline() {
        long now = System.nanoTime();
        if (recoverUntil != 0 && now - recoverUntil >= 0) {
            closeQuietly(listener);
            closeQuietly(socket);
        } else if (ioDeadline != 0 && now - ioDeadline >= 0) {
            ioDeadline = 0;
            closeQuietly(socket);
        }
    }

    private synchronized void checkOpen() throws IOException {
        if (closed) throw new IOException("房间已关闭");
        if (recoverUntil != 0 && System.nanoTime() - recoverUntil >= 0)
            throw new IOException("30 秒内未能恢复与对方的连接");
    }

    private synchronized boolean isClosed() { return closed; }

    private synchronized void markIO(int millis) {
        ioDeadline = millis == 0 ? 0 : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
    }

    long exchange(int local) throws IOException {
        long seq = inputs.queue(local);
        markIO(TIMEOUT_MS);
        try {
            inputs.sendFrom(seq, out);
            return inputs.receive(in);
        } catch (ProtocolException e) {
            throw e;
        } catch (IOException e) {
            markIO(0);
            return recover();
        } finally {
            markIO(0);
        }
    }

    private long recover() throws IOException {
        synchronized (this) {
            checkOpen();
            recoverUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RECOVERY_MS);
        }
        status.accept("连接中断，正在重连…");
        while (true) {
            closeQuietly(socket);
            checkOpen();
            try {
                connectTransport(null, null, status, () -> {
                    if (!host) { join(romHash, coreHash, gameDriver); return true; }
                    return accept(in.readInt(), romHash, coreHash, gameDriver, false);
                });
                markIO(TIMEOUT_MS);
                out.writeLong(inputs.nextNeeded());
                out.flush();
                inputs.sendFrom(in.readLong(), out);
                long pair = inputs.receive(in);
                synchronized (this) {
                    recoverUntil = 0;
                    ioDeadline = 0;
                }
                status.accept("");
                return pair;
            } catch (ProtocolException e) {
                throw e;
            } catch (SecurityException e) {
                throw new IOException("蓝牙联机需要「附近设备」权限", e);
            } catch (IOException e) {
                markIO(0);
                checkOpen();
                retryPause();
            }
        }
    }

    private void retryPause() throws IOException {
        try { Thread.sleep(350); }
        catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("房间已关闭", stopped);
        }
    }

    private static String localAddresses(Context context) throws IOException {
        Set<String> addresses = new LinkedHashSet<>();
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        for (Network net : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(net);
            if (capabilities == null || (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties properties = manager.getLinkProperties(net);
            if (properties == null) continue;
            for (LinkAddress link : properties.getLinkAddresses()) {
                InetAddress ip = link.getAddress();
                if (isLanAddress(ip) && !ip.isLoopbackAddress()) addresses.add(ip.getHostAddress());
            }
        }
        // A tethering interface may have an address without an Android Network.
        if (addresses.isEmpty()) for (NetworkInterface net : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!net.isUp() || net.isLoopback() || net.isPointToPoint()) continue;
            for (java.net.InterfaceAddress link : net.getInterfaceAddresses()) {
                InetAddress ip = link.getAddress();
                if (isLanAddress(ip) && link.getNetworkPrefixLength() < 32) addresses.add(ip.getHostAddress());
            }
        }
        if (addresses.isEmpty()) throw new IOException("未找到局域网 IPv4 地址，请连接 Wi‑Fi");
        return String.join(" / ", addresses);
    }

    static String connectionError(IOException e, boolean playing) {
        if (e instanceof SocketTimeoutException) return playing ? "等待对方响应超时" : "连接超时，请检查房主地址和 Wi‑Fi";
        if (e instanceof java.net.ConnectException) return "无法连接房间，请检查房主是否还在等待";
        if (e instanceof java.net.BindException) return "联机端口已占用，请重新创建房间";
        if (e instanceof java.io.EOFException || e instanceof java.net.SocketException) return "与对方的连接已断开";
        return e.getMessage();
    }

    private synchronized void setListener(Closeable server) throws IOException {
        checkOpen();
        listener = server;
    }

    private synchronized void setSocket(Closeable peer) throws IOException {
        try { checkOpen(); } catch (IOException e) {
            closeQuietly(peer);
            throw e;
        }
        socket = peer;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        closeQuietly(listener);
        closeQuietly(socket);
        network.shutdownNow();
        timeouts.shutdownNow();
    }

    private static void closeQuietly(Closeable resource) {
        if (resource != null) try { resource.close(); } catch (IOException ignored) {}
    }
}
