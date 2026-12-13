package cn.ntu.kebiao.life;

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

/**
 * 校园卡的本地状态：openid、会话 Cookie、学工号、余额缓存。
 * 卡密码（身份证后六位）只用于绑定那一次，绝不写入这里。
 */
final class EcardStore {
    private static final String ALIAS = "ecard_session_v1";
    private final SharedPreferences prefs;

    EcardStore(Context context) {
        prefs = context.getSharedPreferences("ecard", Context.MODE_PRIVATE);
    }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
            return gen.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }

    private void putSecret(String field, String value) {
        try {
            if (value == null) value = "";
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] data = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
            prefs.edit()
                .putString(field + ".iv", Base64.encodeToString(c.getIV(), Base64.NO_WRAP))
                .putString(field, Base64.encodeToString(data, Base64.NO_WRAP))
                .apply();
        } catch (Exception e) {
            prefs.edit().remove(field).remove(field + ".iv").apply();
        }
    }

    private String getSecret(String field) {
        String data = prefs.getString(field, "");
        if (data == null || data.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(),
                new GCMParameterSpec(128, Base64.decode(prefs.getString(field + ".iv", ""), Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            prefs.edit().remove(field).remove(field + ".iv").apply();
            return "";
        }
    }

    String openid() { return getSecret("openid"); }
    void setOpenid(String v) { putSecret("openid", v); }

    String cookie() { return getSecret("cookie"); }
    void setCookie(String v) { putSecret("cookie", v); }

    String idserial() { return getSecret("idserial"); }
    void setIdserial(String v) { putSecret("idserial", v); }

    /** 有 openid 就算已连上；不需要单独记「已绑定」标记 */
    boolean bound() { return !openid().isEmpty(); }
    void setBound(boolean v) { prefs.edit().putBoolean("bound", v).apply(); }

    double balance() { return Double.longBitsToDouble(prefs.getLong("balanceBits", Double.doubleToLongBits(Double.NaN))); }
    long balanceAt() { return prefs.getLong("balanceAt", 0L); }

    /** 余额按位存 double，避免字符串解析误差 */
    void saveBalance(double v) {
        prefs.edit()
            .putLong("balanceBits", Double.doubleToLongBits(v))
            .putLong("balanceAt", System.currentTimeMillis())
            .apply();
    }

    String name() { return prefs.getString("name", ""); }
    String cardNo() { return prefs.getString("cardNo", ""); }
    String accStatus() { return prefs.getString("accStatus", ""); }

    void saveProfile(String name, String cardNo, String accStatus) {
        prefs.edit()
            .putString("name", name == null ? "" : name)
            .putString("cardNo", cardNo == null ? "" : cardNo)
            .putString("accStatus", accStatus == null ? "" : accStatus)
            .apply();
    }

    void clear() {
        prefs.edit().clear().apply();
    }
}
