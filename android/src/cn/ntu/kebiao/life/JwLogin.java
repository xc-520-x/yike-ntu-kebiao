package cn.ntu.kebiao.life;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Map;

/**
 * 教务 Cookie 自持：不靠 WebView，自己用 HttpURLConnection 走一遍 SSO。
 *
 * <p>为什么不用 WebView：隐藏 WebView 在 API 33+ 上对第三方 Cookie、跨站 SSO 跳转、
 * 以及「页面在 1dp 里被裁剪」都很敏感，实测一直落在 login_slogin.html（会话没建立）。
 * 而这一套登录流程本来就是纯表单 POST：密码页 → 滑块校验 → 多因子 → 短信 → 信任设备。
 *
 * <p>产物：tdjw 的 Cookie 串 + csrftoken，交给 {@link JwSession} 直连取数。
 */
final class JwLogin {

    static final String AUTH = "authserver.ntu.edu.cn";
    static final String JW = "tdjw.ntu.edu.cn";
    static final String START =
            "https://authserver.ntu.edu.cn/authserver/login?service=https%3A%2F%2Ftdjw.ntu.edu.cn%2Fsso%2Fjziotlogin";
    /** 滑块所在的页面（longbow.slidercaptcha 的宿主） */
    static final String SLIDER_PAGE =
            "https://authserver.ntu.edu.cn/authserver/cusThemeNtuAutoXXX/static/js/plugin/sliderCaptcha/sliderCaptcha.html";

    private JwLogin() { }

    static final class Jar {
        private final java.util.LinkedHashMap<String, String> m = new java.util.LinkedHashMap<>();

        void put(String host, String line) {
            if (line == null) return;
            int eq = line.indexOf('=');
            if (eq <= 0) return;
            String name = line.substring(0, eq).trim();
            String rest = line.substring(eq + 1);
            int semi = rest.indexOf(';');
            String val = (semi >= 0 ? rest.substring(0, semi) : rest).trim();
            m.put(host + "|" + name, val);
        }

        void absorb(String host, Map<String, List<String>> h) {
            if (h == null) return;
            for (Map.Entry<String, List<String>> e : h.entrySet()) {
                if (e.getKey() == null || !e.getKey().toLowerCase().startsWith("set-cookie")) continue;
                for (String v : e.getValue()) put(host, v);
            }
        }

        String header(String host) {
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (!e.getKey().startsWith(host + "|")) continue;
                if (b.length() > 0) b.append("; ");
                b.append(e.getKey().substring(host.length() + 1)).append('=').append(e.getValue());
            }
            return b.toString();
        }

        String get(String host, String name) { return m.get(host + "|" + name); }

        String dump() {
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (b.length() > 0) b.append(";;");
                b.append(e.getKey()).append('=').append(e.getValue());
            }
            return b.toString();
        }
    }

    interface Log { void w(String s); }

    static Jar newJar() { return new Jar(); }

    static final class Resp {
        int code;
        String url;
        String body;
    }

    static Resp req(String url, String method, String body, String referer, Jar jar, Log log) throws Exception {
        URL u = new URL(url);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        if (referer != null) c.setRequestProperty("Referer", referer);
        String ck = jar.header(u.getHost());
        if (!ck.isEmpty()) c.setRequestProperty("Cookie", ck);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            c.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            byte[] b = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            c.getOutputStream().write(b);
        }
        Resp r = new Resp();
        r.code = c.getResponseCode();
        r.url = c.getURL().toString();
        jar.absorb(u.getHost(), c.getHeaderFields());
        InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
        }
        r.body = new String(out.toByteArray(), "UTF-8");
        if (log != null) log.w("http " + method + " " + r.code + " " + url.substring(0, Math.min(70, url.length()))
                + " len=" + r.body.length());
        return r;
    }

    static void saveText(android.content.Context c, String name, String text) {
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) return;
            FileOutputStream o = new FileOutputStream(new File(dir, name));
            o.write((text == null ? "" : text).getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) { }
    }

    static String pick(String html, String re) {        java.util.regex.Matcher m = java.util.regex.Pattern.compile(re).matcher(html == null ? "" : html);
        return m.find() ? m.group(1) : "";
    }
}
