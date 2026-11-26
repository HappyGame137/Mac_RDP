package com.happygame137.androidrdp;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class SavedPasswords {
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String ALIAS = "rdp-saved-passwords-v1";
    private static final String CIPHER = "AES/GCM/NoPadding";

    private SavedPasswords() {}

    static String encrypt(Profile profile, byte[] password) throws GeneralSecurityException, IOException {
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        cipher.updateAAD(profile.credentialScope().getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(cipher.doFinal(password), Base64.NO_WRAP);
    }

    static byte[] decrypt(Profile profile) throws GeneralSecurityException, IOException {
        String[] parts = profile.savedPassword.split(":", -1);
        if (parts.length != 2) {
            throw new GeneralSecurityException("Invalid saved password");
        }
        Cipher cipher = Cipher.getInstance(CIPHER);
        byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, iv));
        cipher.updateAAD(profile.credentialScope().getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP));
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        Key current = store.getKey(ALIAS, null);
        if (current instanceof SecretKey) {
            return (SecretKey) current;
        }
        if (!create) {
            throw new GeneralSecurityException("Password key is unavailable");
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
