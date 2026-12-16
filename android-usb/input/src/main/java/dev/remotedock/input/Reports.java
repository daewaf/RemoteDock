package dev.remotedock.input;

import java.util.UUID;

/** Internal snapshots. Only authenticated, encrypted records cross the Bluetooth link. */
public final class Reports {
    public static final UUID SERVICE = UUID.fromString("c50897f9-f385-4faa-a923-66f850e57858");
    public static final byte PING = 0, KEYBOARD = 1, MOUSE = 2;
    public static final int SIZE = 9;
    public static final int TIMEOUT_MS = 5000;
    public static final int HANDSHAKE_MS = 15000;

    private Reports() {}

    public static byte[] keyboard(int flags, int a, int b, int c, int d, int e, int f) {
        return new byte[] {KEYBOARD, (byte)flags, 0, (byte)a, (byte)b, (byte)c, (byte)d, (byte)e, (byte)f};
    }

    public static byte[] mouse(int buttons, int x, int y, int wheel) {
        return new byte[] {MOUSE, (byte)(buttons & 7), axis(x), axis(y), axis(wheel), 0, 0, 0, 0};
    }

    private static byte axis(int value) {
        return (byte)Math.max(-127, Math.min(127, value));
    }

    public static byte[] releaseKeys() { return new byte[] {KEYBOARD,0,0,0,0,0,0,0,0}; }
    public static byte[] releaseMouse() { return mouse(0, 0, 0, 0); }
}
