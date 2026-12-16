package dev.remotedock.keys;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import dev.remotedock.input.LinkIdentity;
import dev.remotedock.input.Reports;
import dev.remotedock.input.SecureLink;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Never block the UI or replay keystrokes from a previous connection. */
final class RelayLink implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(256);
    private final BluetoothDevice device;
    private final MainActivity activity;
    private volatile BluetoothSocket socket;
    private volatile boolean closed, ready;
    private volatile long lastReply;

    RelayLink(MainActivity activity, BluetoothDevice device) {
        this.activity = activity;
        this.device = device;
    }

    void start() {
        new Thread(this::run, "DockKeys connect").start();
    }

    void send(byte[] report) {
        if (ready && !queue.offer(report)) disconnect();
    }

    private void disconnect() {
        BluetoothSocket active = socket;
        if (active != null) try { active.close(); } catch (IOException ignored) {}
    }

    private final Runnable check = new Runnable() {
        @Override public void run() {
            if (closed) return;
            if (SystemClock.elapsedRealtime() - lastReply > (ready ? Reports.TIMEOUT_MS : Reports.HANDSHAKE_MS)) {
                disconnect();
            } else main.postDelayed(this, 1000);
        }
    };

    private void run() {
        try (BluetoothSocket radio = device.createRfcommSocketToServiceRecord(Reports.SERVICE)) {
            socket = radio;
            if (closed) return;
            lastReply = SystemClock.elapsedRealtime();
            main.postDelayed(check, 1000);
            radio.connect();
            if (closed || device.getBondState() != BluetoothDevice.BOND_BONDED) return;
            SecureLink channel = LinkIdentity.open(activity, radio, true);
            if (closed) return;
            lastReply = SystemClock.elapsedRealtime();
            ready = true;
            main.post(() -> { if (!closed) activity.connected(device); });
            Thread reader = new Thread(() -> {
                try {
                    while (!closed && channel.read()[0] == Reports.PING) lastReply = SystemClock.elapsedRealtime();
                } catch (IOException ignored) {
                } finally { disconnect(); }
            }, "DockKeys heartbeat");
            reader.start();
            long nextPing = 0;
            while (!closed) {
                long now = SystemClock.elapsedRealtime();
                if (now >= nextPing) {
                    channel.write(new byte[Reports.SIZE]);
                    nextPing = now + 1000;
                }
                byte[] report = queue.poll(nextPing - now, TimeUnit.MILLISECONDS);
                if (report != null && !closed) channel.write(report);
            }
        } catch (GeneralSecurityException e) {
            main.post(() -> { if (!closed) activity.authenticationFailed(this); });
        } catch (IOException | InterruptedException | SecurityException e) {
            // The peer may still be outside its streaming session.
        } finally {
            ready = false;
            main.removeCallbacks(check);
            main.post(() -> { if (!closed) activity.relayLost(this); });
        }
    }

    @Override public void close() {
        closed = true;
        ready = false;
        main.removeCallbacks(check);
        disconnect();
    }
}
