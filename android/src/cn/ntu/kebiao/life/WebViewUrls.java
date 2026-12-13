package cn.ntu.kebiao.life;

import android.webkit.WebView;

import java.util.Locale;

/**
 * 校内站点的 URL 收敛。
 *
 * 为什么要有这个类：`network_security_config` 里把全局明文关掉了（只剩 ecard 例外），
 * 而校内不少页面里的链接写成 `http://`（pay 平台是 `http://…` → 301 → `https://…`）。
 * Chromium 在跟随 301 之前就先拦掉明文，用户看到的是
 * `net::ERR_CLEARTEXT_NOT_PERMITTED` —— 不是网络坏了，是这一段不能在 http 上跑。
 *
 * 处理办法：所有校内域名统一改写成 https（实测 pay / authserver / tdjw / ehall 都支持 https），
 * 改写发生在 loadUrl 与 shouldOverrideUrlLoading 两处，页面里再冒出 http 链接也不会再炸。
 */
public final class WebViewUrls {

    private WebViewUrls() { }

    /** 校内域名一律走 https；其它域原样返回（不擅自改外站协议） */
    public static String secure(String url) {
        if (url == null) return "";
        String low = url.toLowerCase(Locale.ROOT);
        if (low.startsWith("http://") && low.contains("ntu.edu.cn")) {
            return "https://" + url.substring("http://".length());
        }
        return url;
    }

    /** 载入前统一改写；web 为空时静默忽略 */
    public static void load(WebView web, String url) {
        if (web == null) return;
        web.loadUrl(secure(url));
    }

    /** 这个地址是不是缴费平台/认证中心（用来判断"登录是否已经落地"） */
    public static boolean isCampusLoginLanded(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.ROOT);
        if (low.contains("authserver") || low.contains("login")) return false;
        return low.startsWith("https://pay.ntu.edu.cn") && !low.contains("inneruserlogin");
    }
}
