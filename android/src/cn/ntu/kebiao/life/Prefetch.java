package cn.ntu.kebiao.life;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 身份码预热：不开页面也先把身份码取回来落盘。
 *
 * 为什么不放进 PickupActivity：
 *   - 老板的原话是「身份码读取变慢了」，慢在两处——进页面才开始发请求、每轮都要先探活再取码。
 *   - 这里在 App 起来（或回到前台）时用同一个 TaobaoMtop 通道取一次，写进 taobao 偏好；
 *     PickupActivity 打开时先读缓存秒显，170 秒内不再请求身份码。
 *   - 单例锁 + 时间戳保证不会打成一串重复请求。
 */
public final class Prefetch {

    private static final String API_IDENTITY = "mtop.cainiao.pickup.identity.getIdentityMessage";
    private static final String PREF = "taobao";
    private static final String K_CODE = "id_code";
    private static final String K_PHONE = "id_phone";
    private static final String K_AT = "id_at";
    /** 与 PickupActivity.CACHE_TTL_MS 保持一致 */
    static final long TTL_MS = 170_000L;

    private static volatile boolean running;

    private Prefetch() { }

    /** 有登录态 + 缓存将过期才跑，后台线程，绝不阻塞 UI */
    public static void identity(final Context context) {
        if (running) return;
        final Context app = context.getApplicationContext();
        if (app == null) return;
        running = true;
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            String outcome = "skip";
            try {
                SharedPreferences sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
                if (System.currentTimeMillis() - sp.getLong(K_AT, 0L) < TTL_MS) { outcome = "cache-hit"; return; }
                String raw = new SessionStore(app).token();
                if (raw == null || raw.isEmpty()) { outcome = "no-login"; return; }
                TaobaoCookie jar = TaobaoCookie.parse(raw);
                if (jar == null || !jar.authenticated()) { outcome = "no-login"; return; }

                TaobaoMtop.Result r = TaobaoMtop.call(jar, API_IDENTITY, "1.0", "{}", true);
                outcome = "net:" + r.status;
                if (!r.ok() || r.json == null) return;
                org.json.JSONObject data = r.json.optJSONObject("data");
                org.json.JSONObject inner = data == null ? null : data.optJSONObject("data");
                org.json.JSONObject src = inner != null ? inner : (data != null ? data : r.json);
                String code = src.optString("identityCode", "");
                if (code.isEmpty()) { outcome = "empty"; return; }
                sp.edit()
                    .putString(K_CODE, code)
                    .putString(K_PHONE, src.optString("phone", ""))
                    .putLong(K_AT, System.currentTimeMillis())
                    .apply();
                outcome = "saved";
            } catch (Throwable ignored) {
                /* 预热失败什么都不影响，页面自己还会再取一次 */
                outcome = "error";
            } finally {
                android.util.Log.i("YiKe.Prefetch", "identity " + outcome + " " + (System.currentTimeMillis() - t0) + "ms");
                running = false;
            }
        }, "identity-prefetch").start();
    }
}
