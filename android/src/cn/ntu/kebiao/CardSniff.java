package cn.ntu.kebiao;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 校园卡 H5 抓 openid。
 *
 * <p>关键事实：openid 只出现在网络请求的 URL 里，页面文本看不见 —— 所以无障碍那条路是死的，
 * 必须拦请求。这里用 {@link WebViewClient#shouldInterceptRequest} 把每一次子请求的 URL 收下来，
 * 页面一加载完就能从里面把 openid 抠出来。
 *
 * <p>Cookie 借系统 CookieManager（医刻与今日校园共用系统 WebView 的 cookie 罐），
 * 今日校园已经登过的话这里直接是登录态。
 */
public class CardSniff extends android.app.Activity {

    static CardSniff cur;
    private static final Pattern P = Pattern.compile("openid[=/:]([A-Za-z0-9]{16,64})");
    private static final Set<String> SEEN = Collections.synchronizedSet(new LinkedHashSet<String>());

    private WebView web;
    private TextView out;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        cur = this;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        out = new TextView(this);
        out.setTextSize(11);
        out.setTextIsSelectable(true);
        out.setText("打开校园卡页…");

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString("Mozilla/5.0 (Linux; Android 14; BKQ-AN10) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 cpdaily");
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                try {
                    String u = r.getUrl() == null ? "" : r.getUrl().toString();
                    if (!u.isEmpty() && SEEN.add(u)) {
                        String hit = find(u);
                        if (hit != null) onHit(hit);
                    }
                } catch (Throwable ignored) { }
                return null;
            }

            @Override public void onPageFinished(WebView v, String url) {
                String hit = find(url == null ? "" : url);
                if (hit != null) onHit(hit);
                else probeJs();
            }
        });

        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f));
        root.addView(out, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        web.loadUrl("https://card.ntu.edu.cn/home");
        ui.postDelayed(this::probeJs, 4000);
        ui.postDelayed(this::probeJs, 9000);
    }

    /** 页面 JS 里也可能把 openid 放在变量 / localStorage / cookie 里 */
    private void probeJs() {
        if (web == null) return;
        String js = "(function(){try{"
                + "var bag=[location.href,document.cookie,JSON.stringify(localStorage),"
                + "document.documentElement.outerHTML.slice(0,20000)];"
                + "return bag.join('\\n');}catch(e){return '';}})()";
        web.evaluateJavascript(js, r -> {
            String t = r == null ? "" : r.replace("\\\"", "\"").replace("\\/", "/");
            String hit = find(t);
            if (hit != null) onHit(hit);
        });
    }

    private static String find(String s) {
        if (s == null || s.isEmpty()) return null;
        Matcher m = P.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    private void onHit(final String id) {
        ui.post(() -> {
            out.setText("OPENID=" + id + "\n正在绑定…");
            new Thread(() -> {
                boolean ok = cn.ntu.kebiao.life.EcardPublic.bindAndRefresh(CardSniff.this, id);
                ui.post(() -> out.setText("OPENID=" + id + "\n"
                        + (ok ? "已绑定，余额已刷新" : "已绑定，但查余额失败") + "\n"
                        + cn.ntu.kebiao.life.EcardPublic.infoJson(CardSniff.this)));
            }).start();
        });
    }

    /** 给 ProbeActivity 用：把哈希表里的东西吐出来 */
    public static String harvest(android.content.Context c) {
        String hit = null;
        for (String u : new ArrayList<>(SEEN)) {
            String h = find(u);
            if (h != null) { hit = h; break; }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("请求数 ").append(SEEN.size()).append('\n');
        if (hit != null) {
            boolean ok = cn.ntu.kebiao.life.EcardPublic.bindAndRefresh(c, hit);
            sb.append("OPENID=").append(hit).append('\n')
              .append(ok ? "已绑定+余额已刷新" : "已绑定但余额失败").append('\n')
              .append(cn.ntu.kebiao.life.EcardPublic.infoJson(c));
        } else {
            sb.append("没有 openid\n");
            int n = 0;
            for (String u : new ArrayList<>(SEEN)) {
                if (n++ > 25) break;
                sb.append(u).append('\n');
            }
        }
        return sb.toString();
    }

    @Override protected void onDestroy() {
        if (cur == this) cur = null;
        try { if (web != null) { web.stopLoading(); web.destroy(); } } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
