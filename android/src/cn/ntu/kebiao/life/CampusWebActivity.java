package cn.ntu.kebiao.life;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 校园服务容器：把学校的 H5（校园卡、电费、教务……）放进 App 里，
 * 由用户自己在页面上完成统一身份认证登录。
 *
 * 为什么不让 App 代填密码：
 * 实测用固定设备/IP 直连 CAS 会返回「该账号非常用账号或用户名密码有误」，
 * 学校对非常用设备有判定。让用户在真实设备、真实页面里登录最稳，
 * 而且 App 不接触、不存储任何学号密码。
 *
 * Cookie 持久化：登录一次后下次直接进，不用重复登录。
 */
public final class CampusWebActivity extends Activity {
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_PAYMENT = "showPaymentOptions";

    /** 常用入口；可在页面内继续导航，也可以粘贴今日校园里复制的地址 */
    private static final String[][] BOOKMARKS = {
        {"校园登录（统一认证）", "https://authserver.ntu.edu.cn/authserver/login?service=https%3A%2F%2Fpay.ntu.edu.cn%2FsignAuthentication%3Furl%3DopenUserPayProList"},
        {"校园卡余额", "https://pay.ntu.edu.cn/scardrecharge5118Z010"},
        {"校园卡充值", "https://pay.ntu.edu.cn/scard" + "recharge" + "5118" + "Z0" + "10"},
        // 电费登录口（2026-12-11 实测链路）：
        //   /signAuthentication?url=openUserPayProList → JS 跳 authserver 统一身份认证
        //   → 登录后带 ticket 回 pay 建会话 → 进 openUserPayProList。
        // 直接开 pay 根页只会看到「缴费平台账号」表单；旧路由 /elecdetails5118E017 已 404。
        {"宿舍电费", "https://pay.ntu.edu.cn/signAuthentication?url=openUserPayProList"},
        {"教务", "https://tdjw.ntu.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default"},
        {"统一认证", "https://authserver.ntu.edu.cn/authserver/login"},
    };

    private WebView web;
    private TextView status;
    private EditText urlBar;
    /** 自动刷新：每隔 AUTO_MS 重载一次并重抓余额，让首页数字保持最新 */
    private static final long AUTO_MS = 20000L;
    private final android.os.Handler auto = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean autoOn = true;
    /** 统一身份认证是否已在这个 WebView 里落地（落在缴费平台即视为成功） */
    private boolean loggedIn;
    private Runnable autoTask;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        String start = getIntent() != null && getIntent().getStringExtra(EXTRA_URL) != null
            ? getIntent().getStringExtra(EXTRA_URL) : BOOKMARKS[0][1];

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // 顶栏
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(8), dp(10), dp(8));
        Button back = new Button(this);
        back.setText("返回");
        back.setAllCaps(false);
        back.setOnClickListener(v -> { if (web != null && web.canGoBack()) web.goBack(); else finish(); });
        bar.addView(back);
        TextView title = new TextView(this);
        title.setText(getIntent() != null && getIntent().getStringExtra(EXTRA_TITLE) != null
            ? getIntent().getStringExtra(EXTRA_TITLE) : "校园服务");
        title.setTextSize(17);
        title.setTextColor(Color.rgb(26, 37, 53));
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button reload = new Button(this);
        reload.setText("刷新");
        reload.setAllCaps(false);
        reload.setOnClickListener(v -> { if (web != null) web.reload(); });
        bar.addView(reload);
        Button open = new Button(this);
        open.setText("浏览器");
        open.setAllCaps(false);
        open.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(web == null ? start : web.getUrl())));
            } catch (Exception ignored) { }
        });
        bar.addView(open);
        // 抓余额：不猜接口，直接从页面文字里取数字
        Button grab = new Button(this);
        grab.setText("抓余额");
        grab.setAllCaps(false);
        grab.setOnClickListener(v -> grabBalance(false));
        bar.addView(grab);
        // 付款码只能由校园卡官方服务签发；此处提供入口，不从页面数字重新造码。
        Button payCode = new Button(this);
        payCode.setText("校园卡支付");
        payCode.setAllCaps(false);
        payCode.setOnClickListener(v -> showPaymentOptions());
        bar.addView(payCode);
        // 自动刷新开关
        Button autoBtn = new Button(this);
        autoBtn.setText("自动刷新 开");
        autoBtn.setAllCaps(false);
        autoBtn.setOnClickListener(v -> {
            autoOn = !autoOn;
            autoBtn.setText(autoOn ? "自动刷新 开" : "自动刷新 关");
            if (autoOn) scheduleAuto();
            else auto.removeCallbacksAndMessages(null);
            status.setText(autoOn ? "已开启自动刷新：" + (AUTO_MS / 1000) + " 秒重载并重抓一次。" : "已关闭自动刷新。");
        });
        bar.addView(autoBtn);
        root.addView(bar);

        // 地址栏：粘贴今日校园里复制的任意学校页面
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), 0, dp(10), dp(6));
        urlBar = new EditText(this);
        urlBar.setSingleLine(true);
        urlBar.setTextSize(12);
        urlBar.setHint("粘贴学校页面地址，例如从今日校园复制的链接");
        row.addView(urlBar, new LinearLayout.LayoutParams(0, -2, 1));
        Button go = new Button(this);
        go.setText("打开");
        go.setAllCaps(false);
        go.setOnClickListener(v -> {
            String u = urlBar.getText().toString().trim();
            if (u.isEmpty()) return;
            if (!u.startsWith("http")) u = "https://" + u;
            WebViewUrls.load(web, u);
        });
        row.addView(go);
        root.addView(row);

        // 书签
        LinearLayout marks = new LinearLayout(this);
        marks.setPadding(dp(10), 0, dp(10), dp(8));
        for (String[] b : BOOKMARKS) {
            Button m = new Button(this);
            m.setText(b[0]);
            m.setAllCaps(false);
            m.setTextSize(12);
            m.setOnClickListener(v -> WebViewUrls.load(web, b[1]));
            marks.addView(m);
        }
        root.addView(marks);

        status = new TextView(this);
        status.setTextSize(12);
        status.setPadding(dp(14), 0, dp(14), dp(6));
        status.setTextColor(Color.rgb(146, 153, 168));
        status.setText("在这个页面里登录一次，之后会自动记住登录状态。");
        root.addView(status);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) {
                if (urlBar != null) urlBar.setText(url == null ? "" : url);
                // 统一身份认证登录成功后落在缴费平台（https://pay.ntu.edu.cn/…，不含 innerUserLogin）
                if (WebViewUrls.isCampusLoginLanded(url)) {
                    status.setText("校园登录成功：电费、校园卡充值、校园网都在这个会话里，回首页即可查电量。");
                    loggedIn = true;
                } else if (url != null && url.contains("innerUserLogin")) {
                    status.setText("这是缴费平台自己的账号表单。要免注册登录，请点上面「校园登录（统一认证）」。");
                } else {
                    status.setText("已加载。若显示认证错误，请点「统一认证」登录后再回到目标页。");
                }
                // 一卡通页面自动尝试抓一次
                if (isCardUrl(url)) {
                    grabBalance(true);
                }
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req == null || !req.isForMainFrame()) return;
                status.setText("页面没打开（" + (err == null ? 0 : err.getErrorCode()) + "）。检查网络后点「刷新」。");
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                // 页内 http 链接改写成 https 再载入：否则明文被 system 拦成 ERR_CLEARTEXT_NOT_PERMITTED
                String secure = WebViewUrls.secure(url);
                if (!secure.equals(url)) { v.loadUrl(secure); return true; }
                return false;
            }
        });
        // 保留网站自身的提示框，避免支付/认证错误被静默确认。
        web.setWebChromeClient(new WebChromeClient());
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        WebViewUrls.load(web, start);
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_PAYMENT, false)) {
            web.post(this::showPaymentOptions);
        }
        scheduleAuto();
    }

    @Override protected void onResume() {
        super.onResume();
        if (autoOn) scheduleAuto();
    }

    @Override protected void onPause() {
        auto.removeCallbacksAndMessages(null);
        super.onPause();
    }

    /** 只读取校园卡官方域名，避免其他页面的“余额”被写入首页。 */
    private boolean isCardUrl(String url) {
        if (url == null) return false;
        Uri uri = Uri.parse(url);
        String host = uri.getHost();
        return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
            && ("ecard.ntu.edu.cn".equalsIgnoreCase(host) || "card.ntu.edu.cn".equalsIgnoreCase(host));
    }

    /** 从当前官方校园卡页面文字里取余额并保存；silent=true 时只在成功时提示 */
    private void grabBalance(boolean silent) {
        if (web == null) return;
        final String sourceUrl = web.getUrl();
        if (!isCardUrl(sourceUrl)) {
            if (!silent) status.setText("仅能从校园卡官方余额页面读取；请先打开校园卡余额入口并登录。");
            return;
        }
        web.evaluateJavascript(WalletStore.EXTRACT_JS, value -> {
            if (web == null || !sourceUrl.equals(web.getUrl()) || !isCardUrl(web.getUrl())) return;
            String raw = value == null ? "" : value.replace("\"", "").trim();
            if (raw.isEmpty() || "null".equals(raw)) {
                if (!silent) status.setText("这一页没找到「余额」数字。请先登录并把余额页面显示出来，再点「抓余额」。");
                return;
            }
            try {
                double d = Double.parseDouble(raw);
                if (!Double.isFinite(d) || d < 0) {
                    if (!silent) status.setText("余额数值无效，请核对官方页面显示。");
                    return;
                }
                WalletStore.save(this, d);
                status.setText("已读取余额 " + raw + " 元，回首页就能看到。");
                android.widget.Toast.makeText(this, "余额已保存：" + raw + " 元", android.widget.Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                if (!silent) status.setText("读到的内容不是数字：" + raw);
            }
        });
    }

    /** 定时重载并重抓余额 */
    private void scheduleAuto() {
        if (autoTask == null) {
            autoTask = () -> {
                if (!autoOn || web == null || isFinishing()) return;
                String u = web.getUrl();
                if (isCardUrl(u)) {
                    web.reload();
                }
                auto.postDelayed(autoTask, AUTO_MS);
            };
        }
        auto.removeCallbacks(autoTask);
        if (autoOn) auto.postDelayed(autoTask, AUTO_MS);
    }

    /** 官方尚未提供可核验的付款码签发或主扫收单接口，只交给官方页面处理。 */
    private void showPaymentOptions() {
        String current = web == null ? null : web.getUrl();
        final String cardPage = "https://card.ntu.edu.cn/home/openHomePage";
        final String link = current != null && (current.startsWith("https://card.ntu.edu.cn/")
            || current.startsWith("http://card.ntu.edu.cn/")) ? current : cardPage;
        new android.app.AlertDialog.Builder(this)
            .setTitle("校园卡支付")
            .setMessage("付款码和主扫支付需要校园卡官方页面签发与收单，当前没有取得可核验的接口。请在今日校园的校园卡服务中展示官方付款码或使用官方扫一扫；这里不会把卡号或页面数字生成付款码。\n\n充值可打开南通大学缴费平台官网，并在官方页面完成认证及支付。")
            .setPositiveButton("打开充值页面", (d, which) -> {
                WebViewUrls.load(web, BOOKMARKS[1][1]);
            })
            .setNeutralButton("复制校园卡链接", (d, which) -> {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("校园卡服务", link));
                    status.setText("校园卡服务链接已复制；可在今日校园内打开。是否可进入以官方认证为准。");
                }
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    private int dp(int v) { return Math.round(getResources().getDisplayMetrics().density * v); }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) { web.goBack(); return; }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (web != null) { web.stopLoading(); web.destroy(); web = null; }
        super.onDestroy();
    }
}
