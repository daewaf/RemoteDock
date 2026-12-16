package dev.remotedock.input;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** One reader and one writer per paired RFCOMM connection. Discard on any protocol error. */
public final class SecureLink {
    private static final int VERSION = 0x444b5902;
    private static final byte CONTROLLER = 1, STREAM = 2, FINISH = 3;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final SecretKey tx, rx;
    private final Cipher encrypt, decrypt;
    private long sent, received;

    interface Trust {
        // Compare any existing pin before sending a key confirmation. Only persist after mutual proof.
        void check(byte[] fingerprint, boolean remember) throws GeneralSecurityException;
    }

    static SecureLink open(InputStream source, OutputStream sink, boolean controller, KeyPair identity,
                           Trust trust) throws IOException, GeneralSecurityException {
        DataInputStream in = new DataInputStream(source);
        DataOutputStream out = new DataOutputStream(sink);
        byte here = controller ? CONTROLLER : STREAM;
        byte there = controller ? STREAM : CONTROLLER;
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ephemeral = generator.generateKeyPair();

        byte[] local = hello(here, identity.getPublic(), ephemeral.getPublic());
        out.write(local);
        out.flush();
        if (in.readInt() != VERSION || in.readByte() != there) throw new IOException("Unexpected DockKeys peer");
        PublicKey signer = readKey(in);
        PublicKey exchange = readKey(in);
        byte[] remote = hello(there, signer, exchange);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(controller ? local : remote);
        byte[] transcript = digest.digest(controller ? remote : local);
        byte[] fingerprint = digest.digest(signer.getEncoded());
        Signature proof = Signature.getInstance("SHA256withECDSA");
        proof.initSign(identity.getPrivate());
        proof.update(here);
        proof.update(transcript);
        writeField(out, proof.sign());
        out.flush();
        // Android Keystore may choose a signing-only provider. Verify with a fresh instance.
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(signer);
        verifier.update(there);
        verifier.update(transcript);
        if (!verifier.verify(readField(in))) throw new GeneralSecurityException("Invalid peer proof");
        trust.check(fingerprint, false);

        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(ephemeral.getPrivate());
        agreement.doPhase(exchange, true);
        byte[] secret = agreement.generateSecret();
        byte[] prk = null;
        SecureLink link;
        try {
            // RFC 5869 extract, followed by one 32-byte expand block for each direction.
            prk = hmac(transcript, secret);
            link = new SecureLink(in, out, trafficKey(prk, here), trafficKey(prk, there));
        } finally {
            Arrays.fill(secret, (byte)0);
            if (prk != null) Arrays.fill(prk, (byte)0);
        }
        byte[] finished = new byte[Reports.SIZE];
        finished[0] = FINISH;
        link.write(finished);
        if (!MessageDigest.isEqual(finished, link.read())) throw new IOException("Handshake incomplete");
        trust.check(fingerprint, true);
        return link;
    }

    private SecureLink(DataInputStream in, DataOutputStream out, SecretKey tx, SecretKey rx)
            throws GeneralSecurityException {
        this.in = in;
        this.out = out;
        this.tx = tx;
        this.rx = rx;
        encrypt = Cipher.getInstance("AES/GCM/NoPadding");
        decrypt = Cipher.getInstance("AES/GCM/NoPadding");
    }

    private static byte[] hello(byte role, PublicKey identity, PublicKey ephemeral) {
        byte[] a = identity.getEncoded(), b = ephemeral.getEncoded();
        return ByteBuffer.allocate(7 + a.length + b.length).putInt(VERSION).put(role)
                .put((byte)a.length).put(a).put((byte)b.length).put(b).array();
    }

    private static void writeField(DataOutputStream out, byte[] field) throws IOException {
        out.writeByte(field.length);
        out.write(field);
    }

    private static byte[] readField(DataInputStream in) throws IOException {
        int length = in.readUnsignedByte();
        if (length == 0 || length > 128) throw new IOException("Invalid field length");
        byte[] field = new byte[length];
        in.readFully(field);
        return field;
    }

    private static PublicKey readKey(DataInputStream in) throws IOException, GeneralSecurityException {
        byte[] encoded = readField(in);
        ECPublicKey key = (ECPublicKey)KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encoded));
        if (key.getParams().getCurve().getField().getFieldSize() != 256 ||
                !Arrays.equals(encoded, key.getEncoded())) throw new GeneralSecurityException("Unsupported EC key");
        return key;
    }

    private static byte[] hmac(byte[] key, byte[] bytes) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(bytes);
    }

    private static SecretKey trafficKey(byte[] prk, int role) throws GeneralSecurityException {
        byte[] info = ("DockKeys-v2/traffic/" + role + "\001").getBytes(StandardCharsets.US_ASCII);
        return new SecretKeySpec(hmac(prk, info), "AES");
    }

    // The ordered byte stream provides implicit sequence numbers. Lost/repeated records fail GCM.
    private static GCMParameterSpec iv(long sequence) throws IOException {
        if (sequence < 0 || sequence >= 0x100000000L) throw new IOException("Reconnect required");
        return new GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(VERSION).putLong(sequence).array());
    }

    public void write(byte[] frame) throws IOException {
        if (frame.length != Reports.SIZE) throw new IOException("Invalid packet size");
        try {
            encrypt.init(Cipher.ENCRYPT_MODE, tx, iv(sent++));
            out.write(encrypt.doFinal(frame));
            out.flush();
        } catch (GeneralSecurityException e) { throw new IOException("Failed to seal packet", e); }
    }

    public byte[] read() throws IOException {
        byte[] record = new byte[Reports.SIZE + 16];
        in.readFully(record);
        try {
            decrypt.init(Cipher.DECRYPT_MODE, rx, iv(received++));
            return decrypt.doFinal(record);
        } catch (GeneralSecurityException e) { throw new IOException("Rejected packet", e); }
    }
}
