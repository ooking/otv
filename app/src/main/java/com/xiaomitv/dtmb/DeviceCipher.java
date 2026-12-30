package com.xiaomitv.dtmb;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Independent Android Keystore key per data store. The first 12 bytes are the GCM nonce. */
final class DeviceCipher {
    private final String alias;
    private SecretKey secret;

    DeviceCipher(String alias) { this.alias = alias; }

    private synchronized SecretKey key() throws Exception {
        if (secret != null) return secret;
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        secret = (SecretKey) store.getKey(alias, null);
        if (secret == null) {
            KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            secret = generator.generateKey();
        }
        return secret;
    }

    byte[] seal(byte[] input) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = cipher.getIV();
        byte[] data = new byte[iv.length + cipher.getOutputSize(input.length)];
        System.arraycopy(iv, 0, data, 0, iv.length);
        cipher.doFinal(input, 0, input.length, data, iv.length);
        return data;
    }

    byte[] unseal(byte[] data) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, data, 0, 12));
        return cipher.doFinal(data, 12, data.length - 12);
    }

}
