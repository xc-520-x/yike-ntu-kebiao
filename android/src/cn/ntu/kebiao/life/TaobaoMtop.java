package cn.ntu.kebiao.life;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;

/**
 * MTOP H5 网关直调。
 *
 * 参数与重试策略对齐三份实测实现（SchedR / 菜鸟 Loon 插件 / 本机 Node 探针 2026-12-11）：
 *   GET https://h5api.m.taobao.com/h5/{api小写}/{v}/
 *     ?jsv=2.7.4&appKey=12574478&t&sign&api&v[&needLogin=true]&type=originaljson&dataType=json&data
 *     sign = MD5(token & t & appKey & data)，token = _m_h5_tk 下划线前段
 *   Cookie 头必须是整串登录态；Referer/Origin 用 h5.m.taobao.com。
 *
 * 重试：TOKEN_EMPTY / TOKEN_EXPIRED / TOKEN_EXOIRED / FAIL_SYS_ILLEGAL_ACCESS
 *       → 退避 400ms×(n+1)，最多 3 次，每次吸收 Set-Cookie 里的新 _m_h5_tk。
 * 不重试：SESSION_EXPIRED（真过期）、风控 marker、限流。
 */
final class TaobaoMtop {

    enum Status { OK, RELOGIN, RISK, LIMIT, NETWORK, PARSE }

    static final class Result {
        final Status status;
        final JSONObject json;
        final String ret;
        Result(Status status, JSONObject json, String ret) {
            this.status = status; this.json = json; this.ret = ret;
        }
        boolean ok() { return status == Status.OK; }
    }

    private static final String APP_KEY = "12574478";
    private static final String GATEWAY = "https://h5api.m.taobao.com/h5/";
    private static final String REFERER = "https://h5.m.taobao.com/";
    private static final String ORIGIN = "https://h5.m.taobao.com";
    private static final String JSV = "2.7.4";
    private static final String UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/120.0.0.0 Mobile Safari/537.36";

    private static final String[] RETRY_MARKS = {
        "TOKEN_EMPTY", "TOKEN_EXPIRED", "TOKEN_EXOIRED", "FAIL_SYS_ILLEGAL_ACCESS"
    };
    private static final String[] RISK_MARKS = {
        "RGV587_ERROR", "TRAFFIC_LIMIT", "FAIL_BIZ_SYS_LIMIT"
    };

    /** 超时与重试收紧：原来 连接15s + 读20s + 3 次退避，最坏能拖到一分钟以上 */
    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 9000;
    private static final int MAX_ATTEMPTS = 2;
    private static final long BACKOFF_MS = 220L;

    /** 上一次成功用过的 _m_h5_tk：同账号复用，首轮就带有效 sign，省掉 TOKEN_EMPTY 那一来一回 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> TOKEN_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();

    /** 同账号的调用串行化：签名要用令牌，并发会把彼此的 Set-Cookie 打乱 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Object> ACCOUNT_LOCKS =
        new java.util.concurrent.ConcurrentHashMap<>();

    private TaobaoMtop() { }

    static Result call(TaobaoCookie jar, String api, String version, String data) {
        return call(jar, api, version, data, false);
    }

    static Result call(TaobaoCookie jar, String api, String version, String data, boolean needLogin) {
        if (jar == null) return new Result(Status.NETWORK, null, "NO_JAR");
        Object lock = ACCOUNT_LOCKS.computeIfAbsent(jar.fingerprint(), k -> new Object());
        synchronized (lock) {
            return callLocked(jar, api, version, data, needLogin);
        }
    }

    private static Result callLocked(TaobaoCookie jar, String api, String version, String data, boolean needLogin) {
        String lastRet = "";
        final long t0 = System.currentTimeMillis();
        // 令牌复用：上次成功用过的 _m_h5_tk 直接塞回 jar，首轮签名就是有效令牌
        if (tokenOf(jar).isEmpty()) {
            String cached = TOKEN_CACHE.get(jar.fingerprint());
            if (cached != null && !cached.isEmpty()) jar.set("_m_h5_tk", cached);
        }
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String token = tokenOf(jar);
            String t = Long.toString(System.currentTimeMillis());
            String sign = TaobaoCookie.md5(token + "&" + t + "&" + APP_KEY + "&" + data);
            String url = GATEWAY + api.toLowerCase(Locale.ROOT) + "/" + version.toLowerCase(Locale.ROOT) + "/"
                + "?jsv=" + JSV + "&appKey=" + APP_KEY
                + "&t=" + t + "&sign=" + sign
                + "&api=" + enc(api) + "&v=" + enc(version)
                + (needLogin ? "&needLogin=true" : "")
                + "&type=originaljson&dataType=json&data=" + enc(data);

            HttpsURLConnection con = null;
            try {
                con = (HttpsURLConnection) new java.net.URL(url).openConnection();
                con.setConnectTimeout(CONNECT_TIMEOUT_MS);
                con.setReadTimeout(READ_TIMEOUT_MS);
                con.setRequestProperty("Cookie", jar.header());
                con.setRequestProperty("Referer", REFERER);
                con.setRequestProperty("Origin", ORIGIN);
                con.setRequestProperty("User-Agent", UA);
                con.setRequestProperty("Accept", "application/json, text/plain, */*");
                con.setRequestProperty("Accept-Language", "zh-CN,zh-Hans;q=0.9");

                int code = con.getResponseCode();
                String body = readText(code >= 400 ? con.getErrorStream() : con.getInputStream());
                absorbSetCookie(con, jar);
                String freshToken = jar.get("_m_h5_tk");
                if (freshToken != null && !freshToken.isEmpty()) TOKEN_CACHE.put(jar.fingerprint(), freshToken);

                if (code < 200 || code >= 300) {
                    lastRet = "HTTP_" + code;
                    sleep(BACKOFF_MS * (attempt + 1));
                    continue;
                }
                JSONObject json;
                try {
                    json = new JSONObject(body);
                } catch (Exception e) {
                    if (body.contains("punish")) return new Result(Status.RISK, null, "punish");
                    lastRet = "NOT_JSON";
                    sleep(BACKOFF_MS * (attempt + 1));
                    continue;
                }
                JSONArray retArr = json.optJSONArray("ret");
                String ret = retArr == null || retArr.length() == 0 ? "" : retArr.optString(0, "");
                String up = ret.toUpperCase(Locale.ROOT);

                if (up.startsWith("SUCCESS")) {
                    android.util.Log.i("YiKe.Mtop", api + " ok " + (System.currentTimeMillis() - t0) + "ms attempt=" + (attempt + 1));
                    return new Result(Status.OK, json, ret);
                }
                if (up.contains("SESSION_EXPIRED") || up.contains("SESSION_EXOIRED"))
                    return new Result(Status.RELOGIN, json, ret);
                if (up.contains("LIMIT")) return new Result(Status.LIMIT, json, ret);
                if (containsAny(up, RISK_MARKS)) return new Result(Status.RISK, json, ret);
                if (!containsAny(up, RETRY_MARKS)) return new Result(Status.PARSE, json, ret);

                lastRet = ret;
                sleep(BACKOFF_MS * (attempt + 1));
            } catch (Exception e) {
                lastRet = "NET:" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                sleep(BACKOFF_MS * (attempt + 1));
            } finally {
                if (con != null) con.disconnect();
            }
        }
        android.util.Log.i("YiKe.Mtop", api + " gave up " + (System.currentTimeMillis() - t0) + "ms ret=" + lastRet);
        return new Result(Status.NETWORK, null, lastRet);
    }

    /**
     * 会话探活（needLogin=true 的轻量接口）：
     *   OK      → 登录态真实可用（这是"凭据能用"的唯一证据，别靠 cookie 里有没有某个键猜）
     *   RELOGIN → 登录态已失效，必须重登
     *   其余    → 网络/风控，不判定登录状态
     */
    static boolean alive(TaobaoCookie jar) {
        if (jar == null || !jar.authenticated()) return false;
        return call(jar, "mtop.cainiao.pickup.search.getTimeStamp", "1.0", "{}", true).ok();
    }

    /** 链路探针：不需要任何登录态就能 SUCCESS，用来证明签名/URL/UA 形状正确 */
    static boolean transportOk() {
        return call(new TaobaoCookie(), "mtop.common.getTimestamp", "1.0", "{}", false).ok();
    }

    private static String tokenOf(TaobaoCookie jar) {
        String tk = jar.get("_m_h5_tk");
        if (tk == null || tk.isEmpty()) return "";
        int us = tk.indexOf('_');
        return us > 0 ? tk.substring(0, us) : tk;
    }

    private static void absorbSetCookie(HttpsURLConnection con, TaobaoCookie jar) {
        Map<String, List<String>> headers = con.getHeaderFields();
        if (headers == null) return;
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() == null || !"set-cookie".equalsIgnoreCase(e.getKey())) continue;
            if (e.getValue() != null) lines.addAll(e.getValue());
        }
        jar.absorbAll(lines);
    }

    private static boolean containsAny(String hay, String[] needles) {
        for (String n : needles) if (hay.contains(n)) return true;
        return false;
    }

    private static String enc(String raw) {
        try {
            return URLEncoder.encode(raw, "UTF-8");
        } catch (Exception e) {
            return raw;
        }
    }

    private static String readText(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
