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

    /** 直接进扫码付款 */
    public static Intent intentScan(Context ctx) {
        Intent i = new Intent(ctx, EcardActivity.class);
        i.putExtra("scanNow", true);
        return i;
    }
}
