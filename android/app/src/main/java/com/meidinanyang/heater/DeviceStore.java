package com.meidinanyang.heater;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

final class DeviceStore {
    private static final String KEY_ALIAS = "meidi-nanyang.device.v1";
    private final SharedPreferences prefs;

    DeviceStore(Context context) {
        prefs = context.getSharedPreferences("heater", Context.MODE_PRIVATE);
    }

    static final class Profile {
        final String ip;
        final String token;
        final String key;

        Profile(String ip, String token, String key) throws Exception {
            this.ip = HeaterClient.localAddress(ip.trim()).getHostAddress();
            this.token = token.trim();
            this.key = key.trim();
            if (!this.token.matches("[a-fA-F0-9]{128}") || !this.key.matches("[a-fA-F0-9]{64}")) {
                throw new IllegalArgumentException("Token 需有 128 个、Key 需有 64 个十六进制字符");
            }
        }

        static Profile fromJson(JSONObject json) throws Exception {
            return new Profile(json.getString("host"), json.getString("token"), json.getString("key"));
        }
    }

    Profile load() throws Exception {
        String saved = prefs.getString("profile", null);
        if (saved == null) {
            return null;
        }
        byte[] data = Base64.decode(saved, Base64.NO_WRAP);
        if (data.length < 29) {
            throw new IllegalStateException();
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, data, 0, 12));
        byte[] decrypted = cipher.doFinal(data, 12, data.length - 12);
        return Profile.fromJson(new JSONObject(new String(decrypted, StandardCharsets.UTF_8)));
    }

    void save(Profile profile) throws Exception {
        JSONObject json = new JSONObject();
        json.put("host", profile.ip);
        json.put("token", profile.token);
        json.put("key", profile.key);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(json.toString().getBytes(StandardCharsets.UTF_8));
        byte[] data = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, data, 0, iv.length);
        System.arraycopy(encrypted, 0, data, iv.length, encrypted.length);
        if (!prefs.edit().putString("profile", Base64.encodeToString(data, Base64.NO_WRAP)).commit()) {
            throw new IllegalStateException("无法保存设备配置");
        }
    }

    int temperature(int index) {
        return prefs.getInt("preset_" + index, index == 0 ? 38 : 40);
    }

    void temperature(int index, int value) {
        prefs.edit().putInt("preset_" + index, value).apply();
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (existing != null) {
            return existing;
        }
        KeyGenerator keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,
                "AndroidKeyStore");
        keyGenerator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return keyGenerator.generateKey();
    }
}
