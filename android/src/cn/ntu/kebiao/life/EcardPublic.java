package cn.ntu.kebiao.life;

import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

/**
 * 校园卡对外的窄接口：MainActivity 只通过这里读写，不直接碰 EcardStore。
 */
public final class EcardPublic {

    private EcardPublic() { }

    public static boolean bound(Context ctx) {
        try { return new EcardStore(ctx).bound(); } catch (Throwable t) { return false; }
    }

    /** {"ok":true,"value":12.34,"at":1700000000000,"name":"","cardNo":""} 或 {"ok":false} */
    public static String infoJson(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            EcardStore s = new EcardStore(ctx);
            double v = s.balance();
            boolean has = s.bound() && !Double.isNaN(v);
            o.put("ok", has);
            if (has) {
                o.put("value", v);
                o.put("at", s.balanceAt());
                o.put("name", s.name());
                o.put("cardNo", s.cardNo());
            } else if (s.bound()) {
                o.put("bound", true);
                o.put("at", s.balanceAt());
            }
        } catch (Exception e) {
            try { o.put("ok", false); } catch (Exception ignored) { }
        }
        return o.toString();
    }

    public static Intent intent(Context ctx) {
        return new Intent(ctx, EcardActivity.class);
    }

    private static volatile boolean lastOk;

    /** 上一次静默刷新的结果，给调试页显示用 */
    public static boolean lastRefreshOk() { return lastOk; }

    /** 抓到 openid 后一次做完：存进保险箱 → 查一次余额 */
    public static boolean bindAndRefresh(Context ctx, String openid) {
        try {
            EcardStore s = new EcardStore(ctx);
            s.setOpenid(openid);
            s.setBound(true);
        } catch (Throwable ignored) { }
        boolean ok = refreshQuietly(ctx);
        lastOk = ok;
        return ok;
    }

    /**
     * 后台静默刷新余额：不弹界面、不开今日校园，直接打 /home/queryUserMessage。
     * 阻塞调用，必须在子线程里跑。返回 true 表示拿到了新余额。
     */
    public static boolean refreshQuietly(Context ctx) {
        try {
            EcardStore s = new EcardStore(ctx);
            if (!s.bound()) return false;
            JSONObject r = EcardApi.queryUserMessage(s.openid(), s.cookie());
            String cookie = r.optString("_cookie", "");
            if (cookie != null && !cookie.isEmpty()) s.setCookie(cookie);
            double bal = EcardApi.findBalance(r);
            if (Double.isNaN(bal)) return false;
            s.saveBalance(bal);
            s.saveProfile(deep(r, "username", "name", "custname"),
                    deep(r, "idserial", "cardno", "cardnum"),
                    deep(r, "accstatus", "status"));
            // 首页卡片读的是无障碍那条 prefs，这里写一份同格式的，卡片就活了
            CardBalanceService.saveExternalValue(ctx,
                    String.format(java.util.Locale.US, "%.2f", bal), "校园卡接口");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String deep(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v != null && !v.isEmpty() && !"null".equals(v)) return v;
        }
        JSONObject d = o.optJSONObject("resultData");
        if (d != null) for (String k : keys) {
            String v = d.optString(k, "");
            if (v != null && !v.isEmpty() && !"null".equals(v)) return v;
        }
        return "";
    }

    /** 直接进扫码付款 */
    public static Intent intentScan(Context ctx) {
        Intent i = new Intent(ctx, EcardActivity.class);
        i.putExtra("scanNow", true);
        return i;
    }
}
