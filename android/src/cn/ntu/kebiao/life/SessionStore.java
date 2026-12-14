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
 * Tokens stay in app-private storage, encrypted with a device-bound key.
 *
 * 一个 App 里有三套互不相干的登录态（胖乖生活 token、淘宝 Cookie、以后可能还有别的），
 * 以前全挤在同一个槽里，后登录的会把前一个覆盖掉 —— 表现就是"登录了校园生活，快递那边
 * 立刻变成未登录"，反之亦然。所以这里按 slot 分开存，key 一律带 slot 前缀。
 */
public final class SessionStore {
    /** 胖乖生活（洗衣/校园生活）的 Bearer token。 */
    public static final String SLOT_LIFELITE="lifelite";
    /** 淘宝 H5 Cookie（菜鸟取件码）。 */
    public static final String SLOT_TAOBAO="taobao";

    private static final String ALIAS="lifelite_session_v1";
    private static final String LEGACY_DATA="session";
    private static final String LEGACY_IV="iv";

    private final SharedPreferences prefs;
    private final String slot;

    /** 默认槽 = 胖乖生活，保持旧调用点语义不变。 */
    public SessionStore(Context context){this(context,SLOT_LIFELITE);}

    public SessionStore(Context context,String slot){
        prefs=context.getSharedPreferences("session",Context.MODE_PRIVATE);
        this.slot=(slot==null||slot.trim().isEmpty())?SLOT_LIFELITE:slot.trim();
    }

    private String dataKey(){return "session_"+slot;}
    private String ivKey(){return "iv_"+slot;}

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

    public synchronized void save(String token) throws Exception {
        if(token==null||token.trim().isEmpty())throw new IllegalArgumentException("登录响应没有有效会话");
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());
        byte[] encrypted=c.doFinal(token.getBytes(StandardCharsets.UTF_8));
        SharedPreferences.Editor e=prefs.edit()
            .putString(ivKey(),Base64.encodeToString(c.getIV(),Base64.NO_WRAP))
            .putString(dataKey(),Base64.encodeToString(encrypted,Base64.NO_WRAP));
        // 胖乖槽写成功后把旧单槽数据迁走，避免下次启动又读到过期 token。
        if(SLOT_LIFELITE.equals(slot))e.remove(LEGACY_DATA).remove(LEGACY_IV);
        if(!e.commit())throw new IllegalStateException("无法保存登录状态");
    }

    public synchronized String token(){
        String data=prefs.getString(dataKey(),"");
        String iv=prefs.getString(ivKey(),"");
        if(data.isEmpty()||iv.isEmpty())return legacyFor();
        try{
            return decrypt(data,iv);
        }catch(Exception e){
            clear();
            return "";
        }
    }

    /**
     * 2.0.81 之前的单槽数据：只有一个槽时，里面可能是胖乖 token，也可能是淘宝 Cookie。
     * 胖乖槽直接接管；淘宝槽要认 cookie 特征才接管，免得把胖乖 token 当 Cookie 发出去。
     */
    private String legacyFor(){
        String data=prefs.getString(LEGACY_DATA,"");
        String iv=prefs.getString(LEGACY_IV,"");
        if(data.isEmpty()||iv.isEmpty())return "";
        String value;
        try{
            value=decrypt(data,iv);
        }catch(Exception e){
            return "";
        }
        if(SLOT_LIFELITE.equals(slot))return isTaobaoCookie(value)?"":value;
        return isTaobaoCookie(value)?value:"";
    }

    /**
     * 2.0.80 及以前只有一个槽，快递把整串淘宝 Cookie 写了进去。
     * 2.0.81 分槽时「胖乖槽」无条件接管旧槽 —— 结果校园生活把 1.7KB 的 Cookie 当成 token，
     * 本地判成已登录，服务端每个接口都回「业务码 2 未登录」。这里按特征把 Cookie 挡在胖乖槽外。
     */
    private static boolean isTaobaoCookie(String value){
        if(value==null||value.isEmpty())return false;
        return value.indexOf("cookie2=")>=0||value.indexOf("unb=")>=0
            ||value.indexOf("_tb_token_=")>=0||value.indexOf("sgcookie=")>=0;
    }

    private String decrypt(String data,String iv) throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(data,Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }

    public synchronized boolean has(){return !token().isEmpty();}

    /**
     * 体检用：这串登录态是从哪个键读出来的、多长、像不像淘宝 Cookie。
     * 只回长度和布尔值，绝不回内容。排查「本地说已登录、服务端说未登录」时先看这个。
     */
    public String debugState(){
        String data=prefs.getString(dataKey(),"");
        String legacy=prefs.getString(LEGACY_DATA,"");
        String source=data.isEmpty()?(legacy.isEmpty()?"none":"legacy"):"primary";
        String value=token();
        if("none".equals(source))return "none";
        return source+":len="+value.length()+" cookie="+isTaobaoCookie(value);
    }

    public synchronized void clear(){
        SharedPreferences.Editor e=prefs.edit().remove(dataKey()).remove(ivKey());
        if(SLOT_LIFELITE.equals(slot))e.remove(LEGACY_DATA).remove(LEGACY_IV);
        e.apply();
    }

    /** 只清一个槽，别的登录态不受影响。 */
    public static void clear(Context context,String slot){
        new SessionStore(context,slot).clear();
    }
}
