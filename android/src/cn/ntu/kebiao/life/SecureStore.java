package cn.ntu.kebiao.life;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 本机小保险箱：学号 / 密码用 Android Keystore 里的 AES-GCM 密钥加密后再落盘。
 *
 * 只在本机解密，密钥不可导出；卸载即失效。没装硬件 Keystore 的机器会退化成明文不落盘。
 */
public final class SecureStore {
    private static final String PREF = "yike_secure";
    private static final String ALIAS = "yike.power.v1";
    private static final String KEY_USER = "power_user";
    private static final String KEY_PASS = "power_pass";
    /** 教务会话 Cookie 快照：进程被杀也不丢，避免每次冷启动都要重登 */
    private static final String KEY_JW = "jw_cookie";
    /** 缴费平台会话 Cookie 快照：和教务一样落盘，冷启动不用重新输学号密码 */
    private static final String KEY_POWER = "power_cookie";
    private SecureStore() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    private static String seal(String plain) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return Base64.encodeToString(all, Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String open(String sealed) {
        try {
            byte[] all = Base64.decode(sealed, Base64.NO_WRAP);
            if (all.length < 13) return "";
            byte[] iv = new byte[12];
            System.arraycopy(all, 0, iv, 0, 12);
            byte[] ct = new byte[all.length - 12];
            System.arraycopy(all, 12, ct, 0, ct.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 记住的学号（没记就是空串） */
    public static String user(Context c) {
        String v = prefs(c).getString(KEY_USER, "");
        return v.isEmpty() ? "" : open(v);
    }

    /** 记住的密码（没记就是空串） */
    public static String pass(Context c) {
        String v = prefs(c).getString(KEY_PASS, "");
        return v.isEmpty() ? "" : open(v);
    }

    /** 存一份；密码传空串表示不记密码 */
    public static void save(Context c, String user, String pass) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (user == null || user.isEmpty()) e.remove(KEY_USER);
        else e.putString(KEY_USER, seal(user));
        if (pass == null || pass.isEmpty()) e.remove(KEY_PASS);
        else e.putString(KEY_PASS, seal(pass));
        e.apply();
    }

    public static void clear(Context c) {
        prefs(c).edit().remove(KEY_USER).remove(KEY_PASS).apply();
    }

    /** 教务会话 Cookie 快照（形如 name=value; name=value），没存过就是空串 */
    public static String jwCookie(Context c) {
        String v = prefs(c).getString(KEY_JW, "");
        return v.isEmpty() ? "" : open(v);
    }

    /** 存一份 Cookie 快照；传空串等于删掉 */
    public static void saveJwCookie(Context c, String cookie) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (cookie == null || cookie.isEmpty()) e.remove(KEY_JW);
        else e.putString(KEY_JW, seal(cookie));
        e.apply();
    }

    /** 缴费平台（pay.ntu.edu.cn）会话 Cookie 快照 */
    public static String powerCookie(Context c) {
        String v = prefs(c).getString(KEY_POWER, "");
        return v.isEmpty() ? "" : open(v);
    }

    public static void savePowerCookie(Context c, String cookie) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (cookie == null || cookie.isEmpty()) e.remove(KEY_POWER);
        else e.putString(KEY_POWER, seal(cookie));
        e.apply();
    }
}
