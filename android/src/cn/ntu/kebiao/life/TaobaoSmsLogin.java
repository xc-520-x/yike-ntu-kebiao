package cn.ntu.kebiao.life;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/**
 * 淘宝 H5 短信协议登录（4 位验证码）。
 *
 * 为什么走 H5 入口：PC 入口（login.taobao.com + bizEntrance=taobao_pc）会被 havana 判成
 * 无指纹客户端，resultCode 100 强制 iv 二次校验，纯协议过不去；H5 入口
 * （login.m.taobao.com + taobao_h5 + 手机 UA）一次直落完整登录态（SchedR 2026-09-29 真机实测）。
 *
 * 链路：login.htm 取 _csrf 种 Cookie → sendSms.do 拿 smsToken → sms/login.do 落登录态。
 * 约束：send 与 login 必须同一会话（本类持有 jar）；_csrf 会话级，禁止写死。
 */
final class TaobaoSmsLogin {

    enum Outcome { DONE, NEED_SELECT, RISK, FAIL }

    static final class Result {
        final Outcome outcome;
        final TaobaoCookie cookie;   // DONE 时非空
        final String detail;         // 人话；RISK 时 detail 是要打开的 URL
        Result(Outcome o, TaobaoCookie c, String d) { outcome = o; cookie = c; detail = d; }
    }

    private static final String UA =
        "Mozilla/5.0 (Linux; Android 6.0; Nexus 5 Build/MRA58N) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/128.0.0.0 Mobile Safari/537.36";
    private static final String LOGIN_PAGE =
        "https://login.m.taobao.com/havanaone/login/login.htm?bizEntrance=taobao_h5&bizName=taobao&loginFrom=wap_tb";
    private static final String SEND_SMS =
        "https://login.m.taobao.com/havanaone/loginLegacy/sms/sendSms.do?bizEntrance=taobao_h5&bizName=taobao";
    private static final String LOGIN =
        "https://login.m.taobao.com/havanaone/loginLegacy/sms/login.do?bizEntrance=taobao_h5&bizName=taobao";

    private final TaobaoCookie jar = new TaobaoCookie();
    private String csrf = "";
    private String smsToken = "";
    private String phone = "";

    /** ① 打开登录页：种 Cookie + 解析 _csrf */
    Result open() {
        try {
            String html = request(LOGIN_PAGE, null);
            Matcher m = Pattern.compile("\"csrfId\"\\s*:\\s*\"([0-9a-f]+)\"").matcher(html);
            boolean found = m.find();
            if (!found) {
                m = Pattern.compile("_csrf[\"'=:\\s]+([0-9a-f]{32})").matcher(html);
                found = m.find();
            }
            if (found) csrf = m.group(1);
            if (csrf.isEmpty()) return new Result(Outcome.FAIL, null, "登录页没解析到 _csrf，稍后重试");
            return new Result(Outcome.DONE, null, "ok");
        } catch (Exception e) {
            return new Result(Outcome.FAIL, null, netText(e));
        }
    }

    /** ② 发 4 位验证码 */
    Result sendSms(String phoneNumber) {
        phone = phoneNumber;
        try {
            if (csrf.isEmpty()) {
                Result r = open();
                if (r.outcome != Outcome.DONE) return r;
            }
            LinkedHashMap<String, String> form = common();
            form.put("phoneCode", "86");
            form.put("loginId", phoneNumber);
            form.put("loginId2", "");
            form.put("countryCode", "CN");
            form.put("codeLength", "4");
            String body = request(SEND_SMS, form);

            String title = firstGroup(body, "\"titleMsg\"\\s*:\\s*\"([^\"]+)\"");
            if (title != null) return new Result(Outcome.FAIL, null, "发送验证码失败：" + title);
            String token = firstGroup(body, "\"smsToken\"\\s*:\\s*\"([^\"]+)\"");
            if (token == null) return new Result(Outcome.FAIL, null, "没拿到 smsToken（会话可能丢了）");
            smsToken = token;
            return new Result(Outcome.DONE, null, "ok");
        } catch (Exception e) {
            return new Result(Outcome.FAIL, null, netText(e));
        }
    }

    /** ③ 提交 4 位验证码 */
    Result login(String code) {
        if (smsToken.isEmpty()) return new Result(Outcome.FAIL, null, "请先获取验证码");
        if (!code.matches("^\\d{4}$")) return new Result(Outcome.FAIL, null, "验证码是 4 位数字");
        try {
            LinkedHashMap<String, String> form = common();
            form.put("loginId", phone);
            form.put("loginId2", "");
            form.put("phoneCode", "86");
            form.put("countryCode", "CN");
            form.put("smsCode", code);
            form.put("smsToken", smsToken);
            form.put("keepLogin", "false");
            form.put("contextToken", "");
            String body = request(LOGIN, form);

            String title = firstGroup(body, "\"titleMsg\"\\s*:\\s*\"([^\"]+)\"");
            if (title != null) return new Result(Outcome.FAIL, null, "登录失败：" + title);

            String redirect = firstGroup(body, "\"redirectUrl\"\\s*:\\s*\"([^\"]+)\"");
            if (redirect != null) redirect = redirect.replace("\\/", "/");
            if (redirect != null && redirect.contains("multiAccountSelect.htm")) {
                return new Result(Outcome.NEED_SELECT, null, "该手机号绑多个账号，需要先选账号");
            }
            if (redirect != null) {
                String cur = redirect;
                for (int hop = 0; hop < 5 && cur != null; hop++) {
                    HttpsURLConnection con = open(cur, null, false);
                    int code2 = con.getResponseCode();
                    String loc = con.getHeaderField("Location");
                    String page = readText(code2 >= 400 ? con.getErrorStream() : con.getInputStream());
                    jar.absorbAll(setCookies(con));
                    con.disconnect();
                    if (page.contains("window.ivModel") || page.contains("list_strategy_tpl")
                            || cur.contains("iv/verify_modes")) {
                        return new Result(Outcome.RISK, null, bestEntry(cur, page));
                    }
                    if (code2 >= 300 && code2 < 400 && loc != null && !loc.isEmpty()) {
                        cur = new URI(cur).resolve(loc).toString();
                        continue;
                    }
                    break;
                }
            }

            if (!jar.authenticated()) {
                return new Result(Outcome.FAIL, null, "登录返回成功但 Cookie 缺登录态键，请重试");
            }
            // 最终判据不靠响应字段，靠探活：探到才算登录成功
            if (!TaobaoMtop.alive(jar)) {
                return new Result(Outcome.RISK, null, "登录态已落地但探活失败，需要人工完成验证");
            }
            return new Result(Outcome.DONE, jar, "ok");
        } catch (Exception e) {
            return new Result(Outcome.FAIL, null, netText(e));
        }
    }

    TaobaoCookie cookie() { return jar; }

    /**
     * 从 iv 风控响应里挑一个"最可能直接放行"的入口给 WebView。
     *
     * 淘宝 iv 页的 URL 上带 h5Url 参数，那是它自己给的完整登录入口（自带 scene / bizScene /
     * h5Url 全部参数）。直接开它比开 iv 页本身快一步，也少一次"你是陌生人"的重新判定。
     * 响应体里同样可能出现转义过的 "h5Url":"https:\/\/..."，一并捞。
     *
     * 都捞不到就退回原 URL —— 至少不会更差。
     */
    private static String bestEntry(String url, String page) {
        String hit = null;
        if (url != null) {
            Matcher m = Pattern.compile("[?&]h5Url=([^&]+)").matcher(url);
            if (m.find()) hit = m.group(1);
        }
        if (hit == null && page != null) {
            Matcher m = Pattern.compile("\"h5Url\"\\s*:\\s*\"([^\"]+)\"").matcher(page);
            if (m.find()) hit = m.group(1);
        }
        if (hit == null) return url;
        String decoded;
        try {
            decoded = URLDecoder.decode(hit.replace("\\/", "/"), "UTF-8");
        } catch (Exception e) {
            decoded = hit.replace("\\/", "/");
        }
        if (decoded == null || !decoded.startsWith("http")) return url;
        return decoded;
    }

    /** 风控 WebView 里人工过完后：把 WebView 的整串 Cookie 合并进来再探活 */
    boolean mergeWebviewCookie(String header) {
        if (header == null || header.isEmpty()) return false;
        for (String seg : header.split(";")) {
            String p = seg.trim();
            int eq = p.indexOf('=');
            if (eq > 0) jar.set(p.substring(0, eq).trim(), p.substring(eq + 1).trim());
        }
        return TaobaoMtop.alive(jar);
    }

    // ── 底层 ─────────────────────────────────────────────────────────

    private LinkedHashMap<String, String> common() {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("isIframe", "false");
        f.put("banThirdPartyCookie", "false");
        f.put("documentReferer", "");
        f.put("defaultView", "sms");
        f.put("ua", "");
        f.put("umidGetStatusVal", "");
        f.put("screenPixel", "399x683");
        f.put("navlanguage", "zh-CN");
        f.put("navUserAgent", UA);
        f.put("navPlatform", "Linux armv8l");
        f.put("hitRSA2048Gray", "true");
        f.put("bizEntrance", "taobao_h5");
        f.put("bizName", "taobao");
        f.put("_csrf", csrf);
        f.put("lang", "zh_CN");
        f.put("umidToken", "");
        f.put("umidTag", "NOT_INIT");
        f.put("weiBoMpBridge", "");
        f.put("jsVersion", "0.10.37");
        String cna = jar.get("cna");
        f.put("deviceId", cna == null ? "" : cna);
        f.put("pageTraceId", "215046e1" + System.currentTimeMillis() + "a324ad");
        return f;
    }

    private String request(String url, LinkedHashMap<String, String> form) throws Exception {
        HttpsURLConnection con = open(url, form, true);
        int code = con.getResponseCode();
        String body = readText(code >= 400 ? con.getErrorStream() : con.getInputStream());
        jar.absorbAll(setCookies(con));
        con.disconnect();
        return body;
    }

    private HttpsURLConnection open(String url, LinkedHashMap<String, String> form, boolean follow) throws Exception {
        HttpsURLConnection con = (HttpsURLConnection) new java.net.URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        con.setInstanceFollowRedirects(follow);
        con.setRequestProperty("User-Agent", UA);
        con.setRequestProperty("Referer", LOGIN_PAGE);
        String cookie = jar.header();
        if (!cookie.isEmpty()) con.setRequestProperty("Cookie", cookie);
        if (form != null) {
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            con.setRequestProperty("Origin", "https://login.m.taobao.com");
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : form.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                  .append(URLEncoder.encode(e.getValue(), "UTF-8"));
            }
            OutputStream os = con.getOutputStream();
            os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            os.close();
        }
        return con;
    }

    private static List<String> setCookies(HttpsURLConnection con) {
        List<String> out = new ArrayList<>();
        Map<String, List<String>> headers = con.getHeaderFields();
        if (headers == null) return out;
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() == null || !"set-cookie".equalsIgnoreCase(e.getKey())) continue;
            if (e.getValue() != null) out.addAll(e.getValue());
        }
        return out;
    }

    private static String firstGroup(String body, String regex) {
        Matcher m = Pattern.compile(regex).matcher(body);
        return m.find() ? m.group(1) : null;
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

    private static String netText(Exception e) {
        String m = e.getMessage();
        return "网络请求失败：" + (m == null ? e.getClass().getSimpleName() : m);
    }
}
