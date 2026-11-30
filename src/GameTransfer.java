package io.game4.pocket;

import android.content.Context;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.LongConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.json.*;

final class GameTransfer {
    static final int CHUNK = 128 * 1024;
    private static final long MAX_SIZE = 4L * 1024 * 1024 * 1024;

    static final class Offer {
        final String platform, title, name, sourceId;
        final long size;
        final byte[] hash;

        Offer(String platform, String title, String name, String sourceId, long size, byte[] hash)
                throws IOException {
            if (!Library.canSync(platform) || !safeName(name) || title.isEmpty() || title.length() > 240
                    || sourceId.length() > 160 || size <= 0 || size > MAX_SIZE || hash.length != 32)
                throw new Failure("游戏文件信息无效，或文件超过 4 GB");
            this.platform = platform;
            this.title = title;
            this.name = name;
            this.sourceId = sourceId;
            this.size = size;
            this.hash = hash;
        }

        static Offer from(JSONObject game, File file, byte[] hash) throws IOException {
            String name = file.getName();
            if (name.startsWith("cart-") && game.optString("file").toLowerCase(Locale.ROOT).endsWith(".zip")
                    && !name.equals(game.optString("file"))) name = name.substring(5);
            String title = game.optString("title", name).trim();
            if (title.isEmpty()) title = name;
            return new Offer(game.optString("platform"), title.substring(0, Math.min(240, title.length())),
                    name, game.optString("id"), file.length(), hash);
        }

        void write(DataOutputStream out) throws IOException {
            out.writeUTF(platform);
            out.writeUTF(title);
            out.writeUTF(name);
            out.writeUTF(sourceId);
            out.writeLong(size);
            out.write(hash);
        }

        static Offer read(DataInputStream in) throws IOException {
            String platform = in.readUTF(), title = in.readUTF(), name = in.readUTF(), id = in.readUTF();
            long size = in.readLong();
            byte[] hash = new byte[32];
            in.readFully(hash);
            return new Offer(platform, title, name, id, size, hash);
        }

        String id() {
            String suffix = platform.equals("arcade")
                    ? "-" + hex(LinkRoom.digest().digest(name.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8))).substring(0, 16)
                    : "";
            return "shared-" + platform + "-" + hex(hash) + suffix;
        }

        JSONObject game() throws JSONException {
            return new JSONObject().put("id", id()).put("title", title).put("platform", platform).put("file", name);
        }
    }

    static final class Failure extends IOException {
        Failure(String message) { super(message); }
        Failure(String message, Throwable cause) { super(message, cause); }
    }

    static boolean safeName(String name) {
        if (name.isEmpty() || name.startsWith(".") || name.getBytes(StandardCharsets.UTF_8).length > 255) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || Character.isISOControl(c)) return false;
        }
        return true;
    }

    static String hex(byte[] bytes) {
        char[] result = new char[bytes.length * 2];
        String digits = "0123456789abcdef";
        for (int i = 0; i < bytes.length; i++) {
            result[2*i] = digits.charAt((bytes[i] & 255) >>> 4);
            result[2*i+1] = digits.charAt(bytes[i] & 15);
        }
        return new String(result);
    }

    private static File catalog(Context c) { return new File(c.getFilesDir(), "shared-catalog"); }

    static ArrayList<JSONObject> receivedGames(Context c) {
        ArrayList<JSONObject> games = new ArrayList<>();
        File[] files = catalog(c).listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null) return games;
        Arrays.sort(files);
        for (File file : files) try {
            JSONObject game = new JSONObject(Library.read(new FileInputStream(file)));
            if (file.getName().equals(game.getString("id") + ".json")
                    && safeName(game.getString("file")) && Library.canSync(game.getString("platform"))
                    && Library.rawFile(c, game).isFile()) games.add(game);
        } catch (IOException | JSONException ignored) {}
        return games;
    }

    static JSONObject find(Context c, Offer offer, Runnable check) {
        ArrayList<JSONObject> games;
        try { games = Library.localGames(c); }
        catch (IOException | JSONException e) { games = new ArrayList<>(); }
        try { games.addAll(Library.syncedGames(c)); }
        catch (Exception ignored) {}
        games.sort(Comparator.comparingInt(g -> g.optString("id").equals(offer.sourceId) ? 0
                : g.optString("file").equalsIgnoreCase(offer.name) ? 1 : 2));
        for (JSONObject game : games) {
            check.run();
            if (!offer.platform.equals(game.optString("platform"))) continue;
            String name = game.optString("file");
            if (offer.platform.equals("arcade") && !offer.name.equalsIgnoreCase(name)) continue;
            try {
                File raw = Library.rawFile(c, game);
                boolean archive = name.toLowerCase(Locale.ROOT).endsWith(".zip")
                        && !offer.platform.equals("arcade") && !offer.platform.equals("dos");
                if (raw.isFile()) {
                    if (archive) {
                        try (ZipFile zip = new ZipFile(raw)) {
                            ZipEntry entry = Library.cartridge(zip);
                            if (entry == null || entry.getSize() != offer.size) continue;
                        }
                    } else if (raw.length() != offer.size) continue;
                }
                File file = Library.prepare(c, game);
                if (matches(file, offer)) return game;
            } catch (IOException | JSONException ignored) {}
        }
        return null;
    }

    private static boolean matches(File file, Offer offer) throws IOException {
        return file.isFile() && file.length() == offer.size && MessageDigest.isEqual(LinkRoom.fingerprint(file), offer.hash);
    }

    static JSONObject receive(Context c, Offer offer, DataInputStream in, DataOutputStream out,
            LongConsumer progress, Runnable verifying) throws IOException {
        try {
            JSONObject game = offer.game();
            File target = Library.rawFile(c, game);
            File dir = target.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) throw new Failure("无法创建游戏目录");
            try (RandomAccessFile lockFile = new RandomAccessFile(new File(dir, ".transfer.lock"), "rw");
                 FileLock lock = lockFile.getChannel().tryLock()) {
                if (lock == null) throw new Failure("此游戏正在同步");
                if (matches(target, offer)) request(out, offer.size);
                else download(offer, target, in, out, progress, verifying);
                File metadata = new File(catalog(c), offer.id() + ".json");
                Library.atomicCopy(new ByteArrayInputStream(game.toString().getBytes(StandardCharsets.UTF_8)), metadata);
                return game;
            }
        } catch (OverlappingFileLockException e) {
            throw new Failure("此游戏正在同步", e);
        } catch (JSONException e) {
            throw new Failure("无法保存游戏信息", e);
        }
    }

    static void request(DataOutputStream out, long offset) throws IOException {
        out.writeLong(offset);
        out.flush();
    }

    static void download(Offer offer, File target, DataInputStream in, DataOutputStream out,
            LongConsumer progress, Runnable verifying) throws IOException {
        File partial = new File(target.getParentFile(), ".download.part");
        try (RandomAccessFile file = new RandomAccessFile(partial, "rw")) {
            long offset = file.length();
            if (offset > offer.size) offset = 0;
            if (offset != offer.size) offset -= offset % CHUNK;
            if (target.getParentFile().getUsableSpace() < offer.size - offset)
                throw new Failure("存储空间不足，已保留下载进度");
            file.setLength(offset);
            file.seek(offset);
            request(out, offset);
            progress.accept(offset);
            byte[] buffer = new byte[CHUNK];
            while (offset < offer.size) {
                int count = (int)Math.min(buffer.length, offer.size - offset);
                in.readFully(buffer, 0, count);
                try { file.write(buffer, 0, count); }
                catch (IOException e) { throw new Failure("游戏文件写入失败，已保留下载进度", e); }
                offset += count;
                progress.accept(offset);
            }
            file.getFD().sync();
            verifying.run();
        }
        if (!matches(partial, offer)) {
            if (!partial.delete()) throw new Failure("无法清除损坏的下载文件");
            throw new Failure("游戏校验失败，请重试");
        }
        if (!partial.renameTo(target)) throw new Failure("无法保存已下载的游戏");
    }

    static void send(Offer offer, File source, long offset, DataOutputStream out, LongConsumer progress)
            throws IOException {
        if (offset < 0 || offset > offer.size || (offset != offer.size && offset % CHUNK != 0))
            throw new Failure("下载断点无效");
        if (offset == offer.size) return;
        try (RandomAccessFile file = new RandomAccessFile(source, "r")) {
            if (file.length() != offer.size) throw new Failure("源游戏文件已变更");
            file.seek(offset);
            progress.accept(offset);
            byte[] buffer = new byte[CHUNK];
            while (offset < offer.size) {
                int count = (int)Math.min(buffer.length, offer.size - offset);
                file.readFully(buffer, 0, count);
                out.write(buffer, 0, count);
                offset += count;
                progress.accept(offset);
            }
            out.flush();
        }
    }
}
