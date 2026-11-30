package io.game4.pocket;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import android.bluetooth.BluetoothAdapter;

/** Run on two Android devices with app_process and the app APK on CLASSPATH.
 * Host argument: host. Guest arguments: host IPv4 address and printed room code. */
public final class RoomRecoveryCheck {
    public static void main(String[] args) throws Exception {
        run(args, null);
    }

    static void run(String[] args, BluetoothAdapter bluetooth) throws Exception {
        boolean host = args[0].equals("host");
        InetAddress address = host || bluetooth != null ? null : InetAddress.getByName(args[0]);
        try (LinkRoom room = new LinkRoom(host, address, bluetooth, args[0], host ? 0 : Integer.parseInt(args[1]))) {
            System.out.println("Room " + room.roomCode());
            room.connect(null, new byte[32], new byte[32], "", null, System.out::println);
            for (int n = 0; n < 602; n++) {
                if (host && n == 120) Thread.sleep(6500);
                if (!host && n == 360) {
                    ((Closeable)field(room, "socket")).close();
                }
                long pair = room.exchange(input(n, host));
                long expected = n < 2 ? RoomInputs.WARMING_UP :
                    ((long)input(n - 2, host) << 32) | input(n - 2, !host);
                if (pair != expected) throw new AssertionError("Wrong inputs at frame " + n);
                Thread.sleep(12);
            }
            // Both peers must finish sending before either closes its socket.
            DataOutputStream out = (DataOutputStream)field(room, "out");
            DataInputStream in = (DataInputStream)field(room, "in");
            out.writeLong(-1);
            out.flush();
            for (int n = 600; n < 602; n++)
                if (in.readLong() != n || in.readInt() != input(n, !host))
                    throw new AssertionError("Wrong buffered inputs at frame " + n);
            if (in.readLong() != -1) throw new AssertionError("Missing finish marker");
            System.out.println("PASS 600 ordered input pairs");
        }
    }

    private static Object field(LinkRoom room, String name) throws Exception {
        Field f = LinkRoom.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(room);
    }

    private static int input(int n, boolean host) {
        return n % 79 == 0 ? LinkRoom.PAUSED : (n * (host ? 17 : 71)) & 0xffff;
    }
}
