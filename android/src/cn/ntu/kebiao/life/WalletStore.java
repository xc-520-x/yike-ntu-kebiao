package cn.ntu.kebiao.life;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

/**
 * 校园卡余额：ecard.ntu.edu.cn 只在校园网内可达（实测本机出口 46.20.109.167 访问返回 502），
 * 拿不到稳定的接口形态，所以不猜接口，改成「在页面里读数字」。
 *
 * 用户在 App 内打开一卡通查询页并登录，CampusWebActivity 用 DOM 提取余额文本，
 * 存进这里；首页通过桥读缓存值，标注更新时间。
 */
public final class WalletStore {
    private static final String SP = "xvb_wallet";
    private static final String K_VALUE = "value";
    private static final String K_AT = "at";

    private WalletStore() { }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static void save(Context c, double value) {
        sp(c).edit().putFloat(K_VALUE, (float) value).putLong(K_AT, System.currentTimeMillis()).apply();
    }

    public static void clear(Context c) {
        sp(c).edit().clear().apply();
    }

    /** {"ok":true,"value":12.34,"at":1700000000000} 或 {"ok":false} */
    public static JSONObject read(Context c) {
        JSONObject o = new JSONObject();
        try {
            SharedPreferences p = sp(c);
            long at = p.getLong(K_AT, 0);
            if (at <= 0) {
                o.put("ok", false);
                return o;
            }
            o.put("ok", true);
            o.put("value", p.getFloat(K_VALUE, 0f));
            o.put("at", at);
        } catch (Exception e) {
            try { o.put("ok", false); } catch (Exception ignored) { }
        }
        return o;
    }

    /**
     * 在页面 DOM 里找余额数字的脚本。
     * 只取「余额」附近 20 个字符内的第一个数字，找不到返回 null。
     */
    public static final String EXTRACT_JS =
        "(function(){"
        + "var t=document.body?document.body.innerText:'';"
        + "if(!t)return '';"
        + "var re=/余额[^0-9\\-]{0,6}(-?\\d+(?:\\.\\d{1,2})?)/;"
        + "var m=t.match(re);"
        + "if(m)return m[1];"
        + "var re2=/(?:卡内余额|账户余额|可用余额|当前余额)[^0-9\\-]{0,6}(-?\\d+(?:\\.\\d{1,2})?)/;"
        + "var m2=t.match(re2);"
        + "if(m2)return m2[1];"
        + "return '';"
        + "})()";
}