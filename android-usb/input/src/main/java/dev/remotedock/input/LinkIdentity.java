package dev.remotedock.input;

import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.spec.ECGenParameterSpec;

/** Local app identity and first-use pinning inside an authenticated, bonded Bluetooth connection. */
public final class LinkIdentity {
    private static final String ALIAS = "DockKeys.v2.signing";
    private static final String STORE = "AndroidKeyStore";

    private LinkIdentity() {}

    private static synchronized KeyPair identity() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        if (store.containsAlias(ALIAS)) {
            return new KeyPair(store.getCertificate(ALIAS).getPublicKey(), (PrivateKey)store.getKey(ALIAS, null));
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE);
        generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN |
                KeyProperties.PURPOSE_VERIFY).setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build());
        return generator.generateKeyPair();
    }

    private static SharedPreferences pins(Context context) {
        return context.getSharedPreferences("dockkeys_peer_keys", Context.MODE_PRIVATE);
    }

    public static synchronized void forget(Context context, String address) {
        if (address != null) pins(context).edit().remove(address).apply();
    }

    public static SecureLink open(Context context, BluetoothSocket socket, boolean controller)
            throws GeneralSecurityException, IOException {
        String address = socket.getRemoteDevice().getAddress();
        return SecureLink.open(socket.getInputStream(), socket.getOutputStream(), controller, identity(),
                (hash, remember) -> check(context, address, Base64.encodeToString(hash, Base64.NO_WRAP), remember));
    }

    private static synchronized void check(Context context, String address, String key, boolean remember)
            throws GeneralSecurityException {
        SharedPreferences pins = pins(context);
        String known = pins.getString(address, null);
        if (known != null && !known.equals(key)) throw new GeneralSecurityException("Peer identity changed");
        if (known == null && remember && !pins.edit().putString(address, key).commit())
            throw new GeneralSecurityException("Could not persist peer identity");
    }
}
