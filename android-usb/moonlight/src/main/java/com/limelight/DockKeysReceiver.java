package com.limelight;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.input.KeyboardPacket;

import java.io.Closeable;
import java.io.IOException;
import java.security.GeneralSecurityException;

import dev.remotedock.input.LinkIdentity;
import dev.remotedock.input.Reports;
import dev.remotedock.input.SecureLink;
import dev.remotedock.input.StreamInput;

/** One explicitly trusted, bonded controller, only while the stream has input focus. */
public final class DockKeysReceiver implements Closeable {
    public static final String PREFS = "dockkeys";
    public static final String TRUSTED = "trustedV2";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final StreamInput input;
    private final Context context;
    private volatile boolean closed;
    private volatile BluetoothServerSocket server;
    private volatile BluetoothSocket client;
    private volatile long lastPacket;
    private volatile boolean authenticated;

    public static void forget(Context context, String address) {
        LinkIdentity.forget(context, address);
    }

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (closed) return;
            BluetoothSocket active = client;
            int limit = authenticated ? Reports.TIMEOUT_MS : Reports.HANDSHAKE_MS;
            if (active != null && SystemClock.elapsedRealtime() - lastPacket > limit) {
                quietClose(active);
            }
            main.postDelayed(this, 1000);
        }
    };

    DockKeysReceiver(Context activity, NvConnection connection) {
        context = activity.getApplicationContext();
        input = new StreamInput(new StreamInput.Sink() {
            public void key(int key, boolean down, int flags) {
                connection.sendKeyboardInput((short)(0x8000 | key),
                        down ? KeyboardPacket.KEY_DOWN : KeyboardPacket.KEY_UP, (byte)flags, (byte)0);
            }
            public void button(int button, boolean down) {
                if (down) connection.sendMouseButtonDown((byte)button);
                else connection.sendMouseButtonUp((byte)button);
            }
            public void move(int x, int y) { connection.sendMouseMove((short)x, (short)y); }
            public void scroll(int amount) { connection.sendMouseScroll((byte)amount); }
        });
        String trusted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TRUSTED, null);
        if (trusted != null) {
            new Thread(() -> listen(trusted), "DockKeys receiver").start();
            main.postDelayed(watchdog, 1000);
        }
    }

    private void listen(String trusted) {
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) return;
        try (BluetoothServerSocket listener = adapter.listenUsingRfcommWithServiceRecord("DockKeys", Reports.SERVICE)) {
            server = listener;
            while (!closed) {
                try (BluetoothSocket socket = listener.accept()) {
                    BluetoothDevice remote = socket.getRemoteDevice();
                    if (closed || !trusted.equals(remote.getAddress()) ||
                            remote.getBondState() != BluetoothDevice.BOND_BONDED) continue;
                    lastPacket = SystemClock.elapsedRealtime();
                    client = socket;
                    try {
                        if (!closed) receive(socket);
                    } catch (GeneralSecurityException invalid) {
                        main.post(() -> {
                            if (!closed) Toast.makeText(context, "DockKeys 身份验证失败，请核实控制端。若已重装，请忘记旧设备后重新授权", Toast.LENGTH_LONG).show();
                        });
                    } catch (IOException disconnected) {
                        // Keep accepting the same bonded controller after a radio drop.
                    } finally {
                        client = null;
                        authenticated = false;
                        main.post(() -> { if (!closed) input.release(); });
                    }
                }
            }
        } catch (IOException | SecurityException e) {
            main.post(() -> {
                if (!closed) Toast.makeText(context, "DockKeys 接收未启动，请检查蓝牙与附近设备权限", Toast.LENGTH_LONG).show();
            });
        }
    }

    private void receive(BluetoothSocket socket) throws IOException, GeneralSecurityException {
        SecureLink channel = LinkIdentity.open(context, socket, false);
        if (closed) return;
        lastPacket = SystemClock.elapsedRealtime();
        authenticated = true;
        main.post(() -> {
            if (!closed && client == socket) Toast.makeText(context, "DockKeys 已加密连接 · 仅控制远程电脑", Toast.LENGTH_SHORT).show();
        });
        while (!closed) {
            byte[] frame = channel.read();
            lastPacket = SystemClock.elapsedRealtime();
            if (frame[0] == Reports.PING) channel.write(frame);
            else if (frame[0] == Reports.KEYBOARD || frame[0] == Reports.MOUSE) {
                main.post(() -> { if (!closed && client == socket) input.accept(frame); });
            } else return;
        }
    }

    private static void quietClose(Closeable socket) {
        if (socket != null) try { socket.close(); } catch (IOException ignored) {}
    }

    @Override public void close() {
        closed = true;
        main.removeCallbacks(watchdog);
        input.release();
        quietClose(client);
        quietClose(server);
    }
}
