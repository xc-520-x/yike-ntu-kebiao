package cn.ntu.kebiao.life;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 南通大学校园卡（金智教育一卡通 H5）原生客户端。
 *
 * 只用两个接口，都只要 openid：
 *   POST /home/queryUserMessage   {openid}                  → 卡余额 / 姓名 / 卡号 / 状态
 *   POST /scan/scanningConsume    {openid, qrcode, paytime} → 学生扫商户码付款（免密码）
 *
 * 不做的事：
 *   · 不收学工号、证件号、手机号、卡密码 —— 绑卡是今日校园里已经完成的事；
 *   · 不做「商户扫我」的付款码 —— 也就不需要生成或轮询任何码。
 *
 * 会话只依赖 openid + JSESSIONID，全部经 Keystore 加密存放。
 */
public final class EcardApi {

    static final String BASE = "https://card.ntu.edu.cn";
    private static final String UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final int CONNECT_MS = 12000;
    private static final int READ_MS = 18000;

    private EcardApi() { }

    /** 一次 HTTP 往返的结果：正文 + 服务端下发的会话 Cookie */
    public static final class Resp {
        public final int code;
        public final String body;
        public final String cookie;
        Resp(int code, String body, String cookie) {
            this.code = code; this.body = body; this.cookie = cookie;
        }
        public boolean ok() { return code >= 200 && code < 400 && body != null; }
    }

    private static String cookieFrom(Map<String, java.util.List<String>> headers, String fallback) {
        if (headers == null) return fallback;
        for (Map.Entry<String, java.util.List<String>> e : headers.entrySet()) {
            if (e.getKey() == null || !"set-cookie".equalsIgnoreCase(e.getKey())) continue;
            for (String raw : e.getValue()) {
                if (raw == null) continue;
                String first = raw.split(";")[0].trim();
                if (first.startsWith("JSESSIONID=") && first.length() > 12) return first;
            }
        }
        return fallback;
    }

    private static Resp request(String path, String method, String cookie, String form) {
        HttpURLConnection con = null;
        try {
            URL url = new URL(path.startsWith("http") ? path : BASE + path);
            con = (HttpURLConnection) url.openConnection();
            con.setRequestMethod(method);
            con.setConnectTimeout(CONNECT_MS);
            con.setReadTimeout(READ_MS);
            con.setInstanceFollowRedirects(false);
            con.setRequestProperty("User-Agent", UA);
            con.setRequestProperty("Accept", "application/json, text/html, */*");
            con.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            con.setRequestProperty("Referer", BASE + "/home/openHomePage");
            if (cookie != null && !cookie.isEmpty()) con.setRequestProperty("Cookie", cookie);
            if (form != null) {
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                OutputStream os = con.getOutputStream();
                os.write(form.getBytes(StandardCharsets.UTF_8));
                os.close();
            }
            int code = con.getResponseCode();
            InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while (in != null && (n = in.read(buf)) != -1) bos.write(buf, 0, n);
            if (in != null) in.close();
            return new Resp(code, bos.toString("UTF-8"), cookieFrom(con.getHeaderFields(), cookie));
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return new Resp(-1, "{\"success\":false,\"message\":\"" + msg.replace("\"", "'") + "\"}", cookie);
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static String enc(Map<String, String> form) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (e.getValue() == null) continue;
            if (sb.length() > 0) sb.append('&');
            try {
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"))
                  .append('=')
                  .append(URLEncoder.encode(e.getValue(), "UTF-8"));
            } catch (Exception ignored) { }
        }
        return sb.toString();
    }

    /** 首页 HTML：既能确认绑定状态，也是发现付款码页面地址的唯一可靠来源 */
    public static Resp homeHtml(String openid, String cookie) {
        return request("/home/openHomePage?openid=" + url(openid), "GET", cookie, null);
    }

    /** 查用户信息（含卡余额） */
    public static JSONObject queryUserMessage(String openid, String cookie) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("openid", openid);
        Resp r = request("/home/queryUserMessage", "POST", cookie, enc(f));
        JSONObject out = parse(r.body);
        if (out == null) {
            out = new JSONObject();
            try {
                out.put("success", false);
                out.put("message", "余额接口返回了非 JSON 内容（HTTP " + r.code + "）");
            } catch (Exception ignored) { }
        }
        try { out.put("_cookie", r.cookie == null ? "" : r.cookie); } catch (Exception ignored) { }
        return out;
    }

    /** 付款码（商户扫我）与绑卡表单已移除：只保留「我扫商户码」的主扫付款。 */

    /**
     * 主扫付款：食堂/商户出示二维码，学生用手机扫它，直接扣款。
     *
     * 对照 /js/homepage/index.js:66-123 的 scanBtn()：三个参数 openid、qrcode、paytime，
     * 全程没有密码字段 —— 这正是「扫一扫直接支付、免密」的实现。
     */
    public static JSONObject scanConsume(String qrcode, String openid, String cookie) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("openid", openid);
        f.put("qrcode", qrcode);
        f.put("paytime", String.valueOf(System.currentTimeMillis()));
        Resp r = request("/scan/scanningConsume", "POST", cookie, enc(f));
        JSONObject out = parse(r.body);
        if (out == null) {
            out = new JSONObject();
            try {
                out.put("success", false);
                out.put("message", r.code == -1 ? "网络不可用" : "扣款接口返回了非 JSON 内容（HTTP " + r.code + "）");
            } catch (Exception ignored) { }
        }
        return out;
    }

    /** 绑定状态：首页出现「校园卡绑定」表单就是未绑定 */
    public static boolean looksUnbound(String html) {
        return html != null && html.contains("校园卡绑定");
    }

    public static boolean looksAuthError(String html) {
        return html != null && html.contains("认证错误");
    }

    /**
     * 在响应 JSON 里递归找余额字段。各家字段名不一致（cardbalance / balance / accbalance…），
     * 这里只认“键名含 balance 且值是数字”的项，避免把卡号当余额。
     */
    public static double findBalance(Object node) {
        Double v = findBalanceNode(node, 0);
        return v == null ? Double.NaN : v;
    }

    private static Double findBalanceNode(Object node, int depth) {
        if (node == null || depth > 4) return null;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object val = o.opt(k);
                if (k != null && k.toLowerCase(java.util.Locale.ROOT).contains("balance")) {
                    Double d = toNumber(val);
                    if (d != null) return d;
                }
            }
            it = o.keys();
            while (it.hasNext()) {
                Double d = findBalanceNode(o.opt(it.next()), depth + 1);
                if (d != null) return d;
            }
        } else if (node instanceof org.json.JSONArray) {
            org.json.JSONArray a = (org.json.JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                Double d = findBalanceNode(a.opt(i), depth + 1);
                if (d != null) return d;
            }
        }
        return null;
    }

    private static Double toNumber(Object v) {
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try { return Double.parseDouble(((String) v).trim()); } catch (Exception e) { return null; }
        }
        return null;
    }

    private static JSONObject parse(String body) {
        if (body == null) return null;
        String t = body.trim();
        if (!t.startsWith("{")) return null;
        try { return new JSONObject(t); } catch (Exception e) { return null; }
    }

    private static String url(String v) {
        try { return URLEncoder.encode(v == null ? "" : v, "UTF-8"); } catch (Exception e) { return ""; }
    }
}
