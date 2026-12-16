package dev.remotedock.input;

import java.util.Arrays;

/** Converts HID snapshots into the key and button transitions expected by Moonlight. */
public final class StreamInput {
    public interface Sink {
        void key(int virtualKey, boolean down, int modifiers);
        void move(int x, int y);
        void button(int button, boolean down);
        void scroll(int amount);
    }

    private final Sink sink;
    private final boolean[] keys = new boolean[102];
    private final boolean[] next = new boolean[keys.length];
    private int modifiers, buttons;

    public StreamInput(Sink sink) { this.sink = sink; }

    public void release() {
        accept(Reports.releaseKeys());
        accept(Reports.releaseMouse());
    }

    public void accept(byte[] frame) {
        if (frame.length != Reports.SIZE) throw new IllegalArgumentException("Bad report size");
        if (frame[0] == Reports.MOUSE) {
            int pressed = frame[1] & 7;
            for (int bit = 0; bit < 3; bit++) {
                int mask = 1 << bit;
                if (((buttons ^ pressed) & mask) != 0) {
                    // HID uses left/right/middle, Moonlight uses left/middle/right.
                    sink.button(bit == 0 ? 1 : 4 - bit, (pressed & mask) != 0);
                }
            }
            buttons = pressed;
            if (frame[2] != 0 || frame[3] != 0) sink.move(frame[2], frame[3]);
            if (frame[4] != 0) sink.scroll(frame[4]);
            return;
        }
        if (frame[0] != Reports.KEYBOARD) return;
        Arrays.fill(next, false);
        for (int i = 3; i < frame.length; i++) {
            int usage = frame[i] & 255;
            if (usage < next.length && virtualKey(usage) != 0) next[usage] = true;
        }
        // Release ordinary keys before lifting Ctrl/Shift. Press modifiers first on a new chord.
        for (int i = 4; i < keys.length; i++) {
            if (keys[i] && !next[i]) sink.key(virtualKey(i), false, flags());
        }
        int updated = frame[1] & 255;
        for (int i = 0; i < 8; i++) {
            int mask = 1 << i;
            if (((modifiers ^ updated) & mask) == 0) continue;
            modifiers ^= mask;
            sink.key(virtualKey(224 + i), (updated & mask) != 0, flags());
        }
        for (int i = 4; i < keys.length; i++) {
            if (!keys[i] && next[i]) sink.key(virtualKey(i), true, flags());
        }
        System.arraycopy(next, 0, keys, 0, keys.length);
    }

    private int flags() {
        int sides = (modifiers | (modifiers >> 4)) & 15;
        return (sides & 12) | ((sides & 1) << 1) | ((sides & 2) >> 1);
    }

    private static final int[] SPECIAL = {
        // HID 40..57: Enter through Caps Lock
        13, 27, 8, 9, 32, 0xbd, 0xbb, 0xdb, 0xdd, 0xdc, 0, 0xba, 0xde, 0xc0, 0xbc, 0xbe, 0xbf, 20
    };
    private static final int[] NAV = {
        // HID 70..88: Print Screen, navigation cluster and number pad operators
        44, 145, 19, 45, 36, 33, 46, 35, 34, 39, 37, 40, 38, 144, 111, 106, 109, 107, 13
    };
    private static final int[] MOD = {0xa2, 0xa0, 0xa4, 0x5b, 0xa3, 0xa1, 0xa5, 0x5c};

    public static int virtualKey(int usage) {
        if (usage >= 4 && usage <= 29) return 'A' + usage - 4;
        if (usage >= 30 && usage <= 39) return '0' + (usage - 29) % 10;
        if (usage >= 40 && usage <= 57) return SPECIAL[usage - 40];
        if (usage >= 58 && usage <= 69) return 112 + usage - 58;
        if (usage >= 70 && usage <= 88) return NAV[usage - 70];
        if (usage >= 89 && usage <= 98) return 96 + (usage - 88) % 10;
        if (usage == 99) return 110;
        if (usage == 101) return 93;
        if (usage >= 224 && usage <= 231) return MOD[usage - 224];
        return 0;
    }
}
