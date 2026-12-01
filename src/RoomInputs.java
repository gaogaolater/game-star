package io.game4.pocket;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ProtocolException;

/** Accessed only by the room's network thread. */
final class RoomInputs {
    static final long WARMING_UP = -1L;
    private static final int DELAY = 2;
    // A peer can be a full input window ahead when the connection breaks.
    private final int[] history = new int[2 * (DELAY + 1)];
    private long sent, consumed;

    long queue(int local) {
        long seq = sent++;
        history[index(seq)] = local;
        return seq;
    }

    long nextNeeded() { return consumed; }

    void sendFrom(long first, DataOutputStream out) throws IOException {
        if (first < Math.max(0, sent - history.length) || first > sent)
            throw new ProtocolException("无法恢复联机帧序号");
        for (long seq = first; seq < sent; seq++) {
            out.writeLong(seq);
            out.writeInt(history[index(seq)]);
        }
        out.flush();
    }

    long receive(DataInputStream in) throws IOException {
        if (!canReceive()) return WARMING_UP;
        long seq = in.readLong();
        int remote = in.readInt();
        return receive(seq, remote);
    }

    boolean canReceive() { return sent - consumed > DELAY; }

    long receive(long seq, int remote) throws ProtocolException {
        if (seq != consumed || (remote & ~(LinkRoom.PAUSED | 0xffff)) != 0)
            throw new ProtocolException("联机数据不同步");
        long pair = ((long)history[index(seq)] << 32) | remote;
        consumed++;
        return pair;
    }

    private int index(long seq) { return (int)(seq % history.length); }
}
