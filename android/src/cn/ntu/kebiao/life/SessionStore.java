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

/** Tokens stay in app-private storage, encrypted with a device-bound key. */
public final class SessionStore {
    private static final String ALIAS="lifelite_session_v1";
    private final SharedPreferences prefs;
    public SessionStore(Context context){prefs=context.getSharedPreferences("session",Context.MODE_PRIVATE);}
    private SecretKey key() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(!store.containsAlias(ALIAS)){
            KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            return gen.generateKey();
        }
        return (SecretKey)store.getKey(ALIAS,null);
    }
    synchronized void save(String token) throws Exception {
        if(token==null||token.trim().isEmpty())throw new IllegalArgumentException("登录响应没有有效会话");
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());
        byte[] encrypted=c.doFinal(token.getBytes(StandardCharsets.UTF_8));
        boolean ok=prefs.edit().putString("iv",Base64.encodeToString(c.getIV(),Base64.NO_WRAP))
            .putString("session",Base64.encodeToString(encrypted,Base64.NO_WRAP)).commit();
        if(!ok)throw new IllegalStateException("无法保存登录状态");
    }
    public synchronized String token(){
        String data=prefs.getString("session","");if(data.isEmpty())return "";
        try{
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(prefs.getString("iv",""),Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(data,Base64.NO_WRAP)),StandardCharsets.UTF_8);
        }catch(Exception e){clear();return "";}
    }
    synchronized void clear(){prefs.edit().remove("session").remove("iv").apply();}
}
