package cn.ntu.kebiao.life;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Base64;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import java.io.ByteArrayOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 快递页（WebView 里的「快递」tab）用的取件数据。
 *
 * 以前「快递」tab 只有一张静态说明卡，要看身份码必须点进 PickupActivity。
 * 这里把「身份码 + 待取包裹」一次性取好、打包成 JSON 交给前端渲染，
 * 前端只负责画，不再关心 mtop 协议。
 *
 * 必须在工作线程调用（内部是阻塞 HTTP）。
 */
public final class PickupApi {
    static final String API_IDENTITY = "mtop.cainiao.pickup.identity.getIdentityMessage";
    static final String API_PACKAGES = "mtop.cainiao.pickup.search.queryMultiStationPackages";

    private PickupApi() { }

    /** 取件数据快照。失败也返回合法 JSON，前端按 ok/error 分支。 */
    public static String fetch(Context context) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false);
            out.put("logged", false);
            out.put("code", "");
            out.put("phone", "");
            out.put("phoneTail", "");
            out.put("boundPhone", "");
            out.put("hasBound", false);
            out.put("account", "");
            out.put("packages", new JSONArray());
            out.put("error", "");

            String raw = new SessionStore(context, SessionStore.SLOT_TAOBAO).token();
            TaobaoCookie jar = TaobaoCookie.parse(raw);
            if (jar == null || !jar.authenticated()) {
                out.put("error", "NO_LOGIN");
                return out.toString();
            }
            out.put("logged", true);

            String error = "";
            String code = "";
            String phone = "";
            String account = "";

            TaobaoMtop.Result idr = TaobaoMtop.call(jar, API_IDENTITY, "1.0", "{}", true);
            dumpIdentity(context, idr);
            if (idr.ok()) {
                code = deepString(idr.json, "identityCode");
                // 注意：这个接口回的手机号本来就是打码态（183****8096），
                // 别再按 11 位纯数字去校验，否则永远拿不到号。
                phone = deepString(idr.json, "phone");
                account = deepString(idr.json, "accountName");
            } else {
                error = retOf(idr);
            }

            android.content.SharedPreferences sp =
                context.getSharedPreferences(Prefetch.PREF, Context.MODE_PRIVATE);
            if (code.isEmpty()) {
                // 接口挂了就用 Prefetch 落盘的缓存顶一下，至少别让页面空着。
                code = sp.getString(Prefetch.K_CODE, "");
                if (phone.isEmpty()) phone = sp.getString(Prefetch.K_PHONE, "");
            }
            if (!code.isEmpty()) {
                try {
                    sp.edit().putString(Prefetch.K_CODE, code)
                        .putString(Prefetch.K_PHONE, phone)
                        .putLong(Prefetch.K_AT, System.currentTimeMillis()).apply();
                } catch (Throwable ignored) { }
            }

            out.put("code", code);
            out.put("phone", phone);
            out.put("phoneTail", tailOf(phone));
            out.put("boundPhone", maskedTail(phone));
            out.put("hasBound", !phone.trim().isEmpty());
            out.put("account", account);

            JSONArray rows = new JSONArray();
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            for (int page = 1; page <= 3; page++) {
                String data = "{\"stationType\":\"XY\",\"pageNo\":" + page + ",\"pageSize\":20}";
                TaobaoMtop.Result r = TaobaoMtop.call(jar, API_PACKAGES, "1.0", data, true);
                if (!r.ok()) {
                    if (error.isEmpty()) error = retOf(r);
                    break;
                }
                JSONObject outer = r.json.optJSONObject("data");
                JSONObject inner = outer == null ? null : outer.optJSONObject("data");
                JSONArray stations = inner == null ? null : inner.optJSONArray("stationPackageAssembleList");
                if (stations == null) break;
                collect(stations, rows, seen);
                if (stations.length() == 0) break;
            }
            out.put("packages", rows);
            out.put("ok", !code.isEmpty() || rows.length() > 0);
            out.put("error", error);
            out.put("at", System.currentTimeMillis());
            return out.toString();
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", "EX:" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
            } catch (Exception ignored) { }
            return out.toString();
        }
    }

    /** 身份码条形码（Code128）→ data:image/png;base64,… 供 <img> 直接显示。 */
    public static String barcodeDataUrl(String content, int width, int height) {
        if (content == null || content.trim().isEmpty()) return "";
        try {
            com.google.zxing.common.BitMatrix matrix = new MultiFormatWriter().encode(
                content.trim(), BarcodeFormat.CODE_128, Math.max(1, width), Math.max(1, height));
            int w = matrix.getWidth(), h = matrix.getHeight();
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) pixels[row + x] = matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
            }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, w, 0, 0, w, h);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            bmp.recycle();
            return "data:image/png;base64,"
                + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 把身份码接口的原始响应落到 App 外部目录 dbg/identity.json。
     * 只在排查「手机号字段叫什么」时用得上，不参与任何业务逻辑，也不上传。
     */
    static void dumpIdentity(Context context, TaobaoMtop.Result r) {
        try {
            java.io.File dir = context.getExternalFilesDir("dbg");
            if (dir == null) return;
            if (!dir.exists() && !dir.mkdirs()) return;
            String text = (r == null || r.json == null) ? "{\"ret\":\"none\"}" : r.json.toString();
            java.io.FileOutputStream fos = new java.io.FileOutputStream(new java.io.File(dir, "identity.json"));
            try {
                fos.write(text.getBytes("UTF-8"));
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) { }
    }

    /** 取末 4 位数字，拿不到就空串。 */
    public static String tailOf(String phone) {
        String digits = phone == null ? "" : phone.replaceAll("[^0-9]", "");
        return digits.length() >= 4 ? digits.substring(digits.length() - 4) : "";
    }

    /**
     * 手机号打码：只留前 3 后 4，中间固定 4 个星。前端据此渲染「尾号」。
     * 空串进、空串出 —— 没绑号就别编一个出来。
     */
    public static String maskedTail(String phone) {
        if (phone == null) return "";
        String t = phone.trim();
        if (t.isEmpty()) return "";
        // 这个接口回来的本来就是打码态（183****8096），原样用，别再按 11 位纯数字卡。
        if (t.contains("*")) return t;
        String digits = t.replaceAll("[^0-9]", "");
        if (digits.length() < 11) return "";
        digits = digits.substring(digits.length() - 11);
        return digits.substring(0, 3) + "****" + digits.substring(7);
    }

    static String retOf(TaobaoMtop.Result r) {
        if (r == null) return "";
        if (r.ret != null && !r.ret.isEmpty()) return r.ret;
        if (r.status == TaobaoMtop.Status.RELOGIN) return "FAIL_SYS_SESSION_EXPIRED";
        if (r.status == TaobaoMtop.Status.RISK) return "RISK";
        if (r.status == TaobaoMtop.Status.LIMIT) return "LIMIT";
        return "";
    }

    static String deepString(JSONObject json, String key) {
        if (json == null) return "";
        JSONObject data = json.optJSONObject("data");
        JSONObject inner = data == null ? null : data.optJSONObject("data");
        if (inner != null && inner.has(key)) return inner.optString(key, "");
        if (data != null && data.has(key)) return data.optString(key, "");
        return json.optString(key, "");
    }

    private static void collect(JSONArray stations, JSONArray out, java.util.Set<String> seen) {
        for (int i = 0; i < stations.length(); i++) {
            JSONObject station = stations.optJSONObject(i);
            if (station == null) continue;
            JSONObject meta = station.optJSONObject("stationMessageDTO");
            String stationName = meta == null ? "" : firstOf(meta, "stationName", "name");
            if (stationName.isEmpty()) stationName = firstOf(station, "stationName");
            JSONArray groups = station.optJSONArray("groupList");
            if (groups == null) continue;
            for (int j = 0; j < groups.length(); j++) {
                JSONObject group = groups.optJSONObject(j);
                JSONArray packages = group == null ? null : group.optJSONArray("certainPickupWaybillList");
                if (packages == null) continue;
                for (int k = 0; k < packages.length(); k++) {
                    JSONObject pkg = packages.optJSONObject(k);
                    if (pkg == null) continue;
                    String waybill = firstOf(pkg, "waybillNo");
                    if (waybill.isEmpty() || !"3".equals(firstOf(pkg, "status"))
                        || !firstOf(pkg, "signTime").isEmpty()
                        || "true".equalsIgnoreCase(firstOf(pkg, "pickedWaybill"))
                        || !seen.add(waybill)) continue;
                    String pickup = firstOf(pkg, "pickupCode");
                    if (pickup.contains("*") || pickup.contains("•")) pickup = "";
                    try {
                        JSONObject item = new JSONObject();
                        item.put("code", waybill);
                        item.put("pickup", pickup);
                        item.put("name", firstOf(pkg, "packageName", "goodsName", "itemName"));                        item.put("station", stationName);
                        item.put("status", "待取件");                        out.put(item);
                    } catch (Exception ignored) { }
                }
            }
        }
    }

    private static String firstOf(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "").trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
        }
        return "";
    }
}
