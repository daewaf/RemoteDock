package dev.remotedock.input;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class SecureLinkTest {
    private static KeyPair key() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static class Pin implements SecureLink.Trust {
        byte[] hash;
        public void check(byte[] peer, boolean remember) throws GeneralSecurityException {
            if (hash != null && !MessageDigest.isEqual(hash, peer)) throw new GeneralSecurityException();
            if (remember) hash = peer;
        }
    }

    private static class Capture extends OutputStream {
        final OutputStream wire;
        byte[] last;
        boolean tamper;
        Capture(OutputStream wire) { this.wire = wire; }
        public void write(int b) throws IOException { wire.write(b); }
        public void write(byte[] b, int off, int len) throws IOException {
            last = Arrays.copyOfRange(b, off, off+len);
            if (tamper) last[0] ^= 1;
            wire.write(last);
        }
    }

    private final KeyPair controller = key();
    private final Pin controllerPin = new Pin(), streamPin = new Pin();
    public SecureLinkTest() throws Exception {}

    interface Trial { void run(SecureLink client, SecureLink server, Capture wire) throws Exception; }

    private void connect(KeyPair stream, Trial trial) throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket phone = new Socket(listener.getInetAddress(),listener.getLocalPort());
             Socket pad = listener.accept()) {
            phone.setSoTimeout(3000);
            pad.setSoTimeout(3000);
            Capture wire = new Capture(phone.getOutputStream());
            FutureTask<SecureLink> receiver = new FutureTask<>(() -> SecureLink.open(
                    pad.getInputStream(),pad.getOutputStream(),false,stream,streamPin));
            new Thread(receiver).start();
            SecureLink client = SecureLink.open(phone.getInputStream(),wire,true,controller,controllerPin);
            trial.run(client,receiver.get(4,TimeUnit.SECONDS),wire);
        }
    }

    @Test public void roundTripAndReplayRejection() throws Exception {
        connect(key(), (client,server,wire) -> {
            byte[] event = Reports.keyboard(1,6,0,0,0,0,0);
            client.write(event);
            assertArrayEquals(event,server.read());
            assertEquals(event.length + 16, wire.last.length);
            assertFalse(Arrays.equals(event, Arrays.copyOf(wire.last, event.length)));
            server.write(Reports.releaseMouse());
            assertArrayEquals(Reports.releaseMouse(), client.read());
            wire.wire.write(wire.last);
            assertThrows(IOException.class,server::read);
        });
    }

    @Test public void rejectTamperedInputBeforeDelivery() throws Exception {
        connect(key(), (client,server,wire) -> {
            wire.tamper = true;
            client.write(Reports.mouse(2,15,0,0));
            assertThrows(IOException.class,server::read);
        });
    }

    @Test public void newSessionNewKeysAndNoReplayAcrossReconnect() throws Exception {
        KeyPair stream = key();
        byte[][] record = new byte[1][];
        connect(stream, (client,server,wire) -> {
            client.write(Reports.releaseKeys());
            record[0] = wire.last;
            assertArrayEquals(Reports.releaseKeys(),server.read());
        });
        connect(stream, (client,server,wire) -> {
            wire.wire.write(record[0]);
            assertThrows(IOException.class,server::read);
        });
        connect(stream, (client,server,wire) -> {
            client.write(Reports.releaseKeys());
            assertFalse(Arrays.equals(record[0], wire.last));
            assertArrayEquals(Reports.releaseKeys(),server.read());
        });
    }

    @Test public void rejectDifferentReceiverIdentity() throws Exception {
        connect(key(), (client, server, wire) -> {});
        assertNotNull(controllerPin.hash);
        assertNotNull(streamPin.hash);
        assertThrows(GeneralSecurityException.class, () ->
                connect(key(), (client, server, wire) -> fail("Identity changed")));
    }

    @Test public void noLegacyPlaintextFallback() {
        assertThrows(IOException.class, () -> SecureLink.open(
                new ByteArrayInputStream(new byte[]{0x44,0x4b,0x59,1}),new ByteArrayOutputStream(),
                true,controller,controllerPin));
        assertNull(controllerPin.hash);
    }
}
