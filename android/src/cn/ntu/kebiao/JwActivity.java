package cn.ntu.kebiao;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 教务「人工登录」兜底页（2.1.9 起不再是取数通道）。
 *
 * <p>取数全归 {@link cn.ntu.kebiao.life.JwSession}：进程里一份常驻 WebView 会话，
 * 登录一次用到底。只有当自动登录被滑块 / 短信验证 / 密码错误挡住时，
 * JwSession 才会把这一页拉起来 —— 用户在学校页面上自己登完，会话 Cookie 落进同一个
 * CookieManager，JwSession 接着用。
 *
 * <p>所以这一页只做一件事：把学校登录页真的显示出来。
 * 返回给调用方：EXTRA_OK=true 表示「会话里已经有东西了」。
 */
public class JwActivity extends Activity {
    public static final String EXTRA_KIND = "kind";
    public static final String EXTRA_PARAMS = "params";
    public static final String EXTRA_OK = "ok";
    public static final String EXTRA_JSON = "json";
    public static final String EXTRA_ERROR = "error";

    private static final String JW_HOST = "tdjw.ntu.edu.cn";
    private static final String AUTH_HOST = "authserver.ntu.edu.cn";
    private static final String START_URL =
            "https://tdjw.ntu.edu.cn/sso/jziotlogin";
    private static final String PROBE =
            "https://tdjw.ntu.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default";

    private WebView web;
    private TextView status;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean delivered;
    private int probes;
    private int retries;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            getWindow().setStatusBarColor(Color.rgb(247, 249, 252));
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        } catch (Throwable ignored) { }

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setBackgroundColor(Color.WHITE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部一条细提示，不挡页面：告诉用户「登完就好，别关」
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(10), dp(14), dp(10));
        bar.setBackgroundColor(0xF2FFFFFF);
        status = new TextView(this);
        status.setTextSize(12.5f);
        status.setMaxLines(2);
        status.setTextColor(Color.rgb(55, 65, 81));
        status.setText("在这个页面登录一次，之后成绩 / 考试 / 空教室都不再登录");
        bar.addView(status, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button cancel = new Button(this);
        cancel.setText("返回");
        cancel.setAllCaps(false);
        cancel.setTextSize(12.5f);
        cancel.setOnClickListener(v -> finish());
        bar.addView(cancel);
        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));
        setContentView(root);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap fav) {
                say("正在打开 " + shortUrl(url));
            }

            @Override
            public void onReceivedError(WebView v, android.webkit.WebResourceRequest req,
                                        android.webkit.WebResourceError err) {
                if (req == null || !req.isForMainFrame()) return;
                say("加载失败 " + err.getErrorCode() + "："
                        + err.getDescription() + " @ " + shortUrl(String.valueOf(req.getUrl())));
            }

            @Override
            public void onReceivedSslError(WebView v, android.webkit.SslErrorHandler h,
                                           android.net.http.SslError e) {
                say("证书问题 " + e.getPrimaryError() + " @ " + shortUrl(e.getUrl()));
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (delivered || url == null) return;
                String host = hostOf(url);
                if (AUTH_HOST.equals(host)) {
                    say("请在页面上完成登录（含滑块 / 短信验证）");
                    return;
                }
                if (JW_HOST.equals(host) && isDataPage(url)) {
                    // 落到教务业务页 = 会话建好了。再探一次索引页确认，然后交还 JwSession
                    if (probes++ == 0) {
                        cn.ntu.kebiao.life.WebViewUrls.load(web, PROBE);
                        return;
                    }
                    say("登录成功，正在返回…");
                    ui.postDelayed(JwActivity.this::finishOk, 400);
                    return;
                }
                if (JW_HOST.equals(host) && url.contains("/sso/jziotlogin")) {
                    // 负载均衡里有的后端节点没部署 /sso → 404；粘性路由会一直钉在那台上。
                    // 清掉 route 换一台，重试几次必有一次落在有部署的节点上。
                    if (retries++ < 10) {
                        say("正在连接统一身份认证…（第 " + retries + " 次）");
                        ui.postDelayed(() -> {
                            if (delivered) return;
                            killSessionCookies();
                            cn.ntu.kebiao.life.WebViewUrls.load(web, START_URL);
                        }, 700);
                        return;
                    }
                    say("统一身份认证入口一直 404，稍后重试");
                }
            }
        });
        killSessionCookies();
        cn.ntu.kebiao.life.WebViewUrls.load(web, START_URL);
    }

    private void finishOk() {
        if (delivered) return;
        delivered = true;
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_OK, true));
        finish();
    }

    /** 清掉教务侧的会话与粘性路由，让下一次请求重新分配后端 */
    private void killSessionCookies() {
        try {
            CookieManager cm = CookieManager.getInstance();
            String[] urls = {"https://tdjw.ntu.edu.cn/", "https://tdjw.ntu.edu.cn/jwglxt/"};
            for (String u : urls) {
                cm.setCookie(u, "JSESSIONID=; Max-Age=0; Path=/");
                cm.setCookie(u, "route=; Max-Age=0; Path=/");
                cm.setCookie(u, "route=; Max-Age=0; Path=/; Domain=.tdjw.ntu.edu.cn");
                cm.setCookie(u, "route=; Max-Age=0; Path=/; Domain=tdjw.ntu.edu.cn");
            }
            cm.flush();
        } catch (Throwable ignored) { }
    }

    private void say(String msg) {
        if (status != null) status.setText(msg);
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private static String shortUrl(String url) {
        if (url == null) return "";
        String s = url.replace("https://", "").replace("http://", "");
        int q = s.indexOf('?');
        if (q > 0) s = s.substring(0, q);
        return s.length() > 46 ? s.substring(0, 46) + "…" : s;
    }

    /** 教务真正的业务页；登录页 / SSO 中转页都不算 */
    private static boolean isDataPage(String url) {
        if (url == null) return false;
        if (url.contains("/sso/")) return false;
        if (url.contains("login_slogin")) return false;
        if (url.contains("/xtgl/login")) return false;
        return url.contains("/jwglxt/");
    }

    private static String hostOf(String url) {
        try {
            String h = new java.net.URI(url).getHost();
            return h == null ? "" : h;
        } catch (Throwable t) { return ""; }
    }

    private static String quote(String s) {
        try { return JSONObject.quote(s == null ? "" : s); } catch (Exception e) { return "\"\""; }
    }

    @Override
    public void onBackPressed() {
        // 用户在登录页按返回：当作取消，别让前端一直转
        if (!delivered && web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        if (!delivered) { delivered = true; setResult(RESULT_CANCELED); }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        try { if (web != null) { web.stopLoading(); web.destroy(); } } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
