package cn.ntu.kebiao.life;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 淘宝/菜鸟 Cookie jar。
 *
 * 为什么不用 CookieManager：WebView 的 cookie 是"页面状态"，随清缓存消失，而且我们无法确认它
 * 里面到底有哪几个键。登录态必须由我们自己持有整串（协议登录 → 整串落盘 → 原样回传）。
 *
 * 判活判据（三份实测实现一致）：
 *   用户标记 unb | sgcookie | lgc | tracknick | _nk_
 *   且
 *   会话标记 cookie2 | _tb_token_ | _samesite_flag_ | uc1
 * 只看 cookie2 是错的 —— 2026-12-11 实测：匿名请求每次都会下发一个新的 cookie2。
 */
final class TaobaoCookie {

    private static final String[] USER_MARKS = {"unb", "sgcookie", "lgc", "tracknick", "_nk_"};
    private static final String[] SESSION_MARKS = {"cookie2", "_tb_token_", "_samesite_flag_", "uc1"};

    private final LinkedHashMap<String, String> jar = new LinkedHashMap<>();

    static TaobaoCookie parse(String cookieHeader) {
        TaobaoCookie c = new TaobaoCookie();
        if (cookieHeader == null || cookieHeader.isEmpty()) return c;
        for (String seg : cookieHeader.split(";")) {
            String pair = seg.trim();
            int eq = pair.indexOf('=');
            if (eq > 0) c.jar.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
        }
        return c;
    }

    /** 序列化为 Cookie 请求头（顺序稳定，便于对拍） */
    String header() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> e : jar.entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) continue;
            if (out.length() > 0) out.append("; ");
            out.append(e.getKey()).append('=').append(e.getValue());
        }
        return out.toString();
    }

    String get(String name) { return jar.get(name); }

    void set(String name, String value) {
        if (value == null || value.isEmpty()) jar.remove(name); else jar.put(name, value);
    }

    /** 吸收一条 Set-Cookie（只取首个 k=v；deleted / max-age=0 视为删除） */
    void absorb(String setCookieLine) {
        if (setCookieLine == null) return;
        String[] segs = setCookieLine.split(";");
        String nv = segs[0].trim();
        int eq = nv.indexOf('=');
        if (eq <= 0) return;
        String name = nv.substring(0, eq).trim();
        String value = nv.substring(eq + 1).trim();
        boolean deleted = value.isEmpty() || "deleted".equals(value);
        for (int i = 1; i < segs.length && !deleted; i++) {
            String attr = segs[i].trim().toLowerCase(Locale.ROOT).replace(" ", "");
            if (attr.startsWith("max-age=0")) deleted = true;
        }
        if (deleted) jar.remove(name); else jar.put(name, value);
    }

    /** 吸收一批 Set-Cookie；兼容把多条用 ", " 拼成一行的情况，但不切坏 Expires 里的逗号 */
    void absorbAll(List<String> lines) {
        if (lines == null) return;
        for (String line : lines) {
            if (line == null || line.isEmpty()) continue;
            for (String part : line.split(",(?=\\s*[!#$%&'*+\\-.^_`|~0-9A-Za-z]+=)")) absorb(part);
        }
    }

    boolean authenticated() {
        return hasAny(USER_MARKS) && hasAny(SESSION_MARKS);
    }

    private boolean hasAny(String[] names) {
        for (String n : names) {
            String v = jar.get(n);
            if (v != null && !v.isEmpty()) return true;
        }
        return false;
    }

    /** 账号指纹：换号/迟到结果判定的依据。不含密码、不含手机号。 */
    String fingerprint() {
        return md5(nz(jar.get("unb")) + "|" + nz(jar.get("cookie2")) + "|" + nz(jar.get("sgcookie")));
    }

    /** 展示名：tracknick 是 URL 编码昵称；解不出就退 unnn 尾号 */
    String label() {
        String nick = jar.get("tracknick");
        if (nick != null && !nick.isEmpty()) {
            try {
                String decoded = URLDecoder.decode(nick, "UTF-8");
                if (!decoded.isEmpty()) return decoded;
            } catch (UnsupportedEncodingException | IllegalArgumentException ignored) { }
            return nick;
        }
        String unb = jar.get("unb");
        if (unb != null && unb.length() > 4) return "UID ***" + unb.substring(unb.length() - 4);
        return "已登录淘宝账号";
    }

    private static String nz(String s) { return s == null ? "" : s; }

    static String md5(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
