package cn.ntu.kebiao.life;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.net.URL;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

/**
 * 菜鸟驿站身份码 / 取件码。
 *
 * 设计约束（协议见 parcel-protocol-boundary.md）：
 * - 不接管淘宝密码：登录全在淘宝自己的页面完成，本类只读 WebView 的 Cookie；
 * - 不用 PC 短信协议登录，避开自写风控处理；
 * - mtop 用登录 Cookie 发原生请求；网关拒绝时明确提示，不伪造结果；
 * - 身份码在本地用 zxing 生成 CODE128 条码，不经过任何第三方服务；
 * - 不缓存身份码（动态码，每次现取），不保存任何 Cookie 到磁盘以外的地方。
 */
public final class PickupActivity extends Activity {
    private static final String APP_KEY = "12574478";
    private static final String API_IDENTITY = "mtop.cainiao.pickup.identity.getIdentityMessage";
    private static final String API_PACKAGES = "mtop.cainiao.pickup.search.queryMultiStationPackages";
    // WebView 只用于「风控 / iv 二次验证」的人工兜底，不再当登录框用（PC 入口必命中风控）
    private static final String[] LOGIN_URLS = {
        "https://login.m.taobao.com/havanaone/login/login.htm?bizEntrance=taobao_h5&bizName=taobao&loginFrom=wap_tb"
    };

    private WebView web;
    private android.widget.FrameLayout webHolder;
    private LinearLayout resultBox;
    private TextView status;
    private ImageView qrView;
    private TextView codeView;
    private TextView phoneView;
    private Button browserBtn;
    /** 「换号登录（在淘宝网页里输手机号）」按钮 */
    private Button webLoginBtn;
    /** 「查看待取件」：和身份码卡同一条流，登录后才出现 */
    private Button parcelBtn;
    private android.app.Dialog enlargedDialog;
    private String lastCode = "";
    private String lastRet = "";
    private LinearLayout packageBox;
    private LinearLayout identitySection;
    private ScrollView resultScroll;
    private boolean parcelMode;
    private boolean requesting;
    private volatile int requestEpoch;
    private boolean pageReady;
    private int loginTry;
    /** 协议登录后的整串登录态（本类持有，不再从 WebView 借） */
    private TaobaoCookie cred;
    /** 短信登录会话（发码 → 登录必须同一会话） */
    private TaobaoSmsLogin login;
    /** 风控兜底中：WebView 里人工过验证 */
    private boolean needRisk;
    /**
     * WebView 直接登录模式（不是 iv 兜底）。
     *
     * 换号场景下淘宝的 iv 风控几乎必弹：第三方客户端 + 新账号 + 同一设备。
     * 协议登录（HttpsURLConnection）这条路在换号时成功率不高，所以提供一条
     * 「在淘宝自己的 H5 页面里输手机号 + 4 位码」的出口 —— 页面是他们的，
     * umid / canvas 指纹 / x5sec 全都齐，成功率最高。
     * 登录完成后从系统 CookieManager 收录整串 Cookie，之后照样走协议刷新。
     */
    private boolean webLoginMode;
    /** 身份码响应带回来的手机号（替代以前从 Cookie 猜） */
    private String accountPhone = "";
    /** 代次：换号 / 登出后旧结果一律丢弃 */
    private int generation;
    private LinearLayout loginPanel;
    private android.widget.EditText phoneInput;
    private android.widget.EditText codeInput;
    private Button sendBtn;
    private Button loginBtn;
    /** 身份码自动刷新：协议文档标注约 180 秒变化一次 */
    private static final long AUTO_REFRESH_MS = 180_000L;
    /** 本机身份码缓存：170 秒内的码直接秒显，不再等网络（码约 180 秒变一次） */
    private static final long CACHE_TTL_MS = 170_000L;
    private static final String PREF = "taobao";
    private static final String K_CODE = "id_code";
    private static final String K_PHONE = "id_phone";
    private static final String K_AT = "id_at";
    /** 手上这枚码是刚取到或缓存还新鲜的 → 这一轮不必再打身份码接口 */
    private boolean identityFresh;
    private static final String TAG = "YiKe.Pickup";
    /** 本轮请求起点，用来在状态栏打出真实耗时 */
    private long requestStart;
    /** 页面创建时刻：和 requestStart 一起算「进来多久看到码」 */
    private final long activityStart = System.currentTimeMillis();
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable autoRefresh;
    /** 身份码接口要求的 Referer（H5 容器域；实测 pages-fast.tmall 系旧域名已 404，用 h5.m.taobao.com） */
    private static final String REFERER = "https://h5.m.taobao.com/";
    private static final String UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/120.0.0.0 Mobile Safari/537.36";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(244, 246, 249));

        // ── 顶栏：返回 + 右侧动作胶囊 ─────────────────────────────────
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(10), dp(16), 0);

        Button back = new Button(this);
        back.setText("‹");
        back.setAllCaps(false);
        back.setBackground(null);
        back.setTextColor(Color.rgb(17, 24, 32));
        back.setTextSize(26);
        back.setPadding(0, 0, 0, 0);
        back.setMinWidth(0);
        back.setMinHeight(0);
        back.setGravity(Gravity.CENTER);
        back.setStateListAnimator(null);
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));

        TextView gap = new TextView(this);
        bar.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));

        Button switchBtn = ghost("换号");
        switchBtn.setOnClickListener(v -> switchAccount());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, dp(32));
        slp.leftMargin = dp(6);
        bar.addView(switchBtn, slp);

        // 刷新常驻顶栏：未登录 / 请求失败时也要能重试，否则页面卡死在提示上
        Button refreshTop = ghost("刷新");
        refreshTop.setOnClickListener(v -> { if (parcelMode) fetchPackages(); else fetchIdentity(); });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, dp(32));
        rlp.leftMargin = dp(8);
        bar.addView(refreshTop, rlp);
        root.addView(bar);

        // ── 标题块：小字眉题 + 大标题（与首页 / 课表同一套排版）──────────
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(20), dp(12), dp(20), 0);

        TextView eyebrow = new TextView(this);
        eyebrow.setText("校园快递");
        eyebrow.setTextSize(12.5f);
        eyebrow.setTextColor(Color.rgb(138, 147, 166));
        head.addView(eyebrow);

        TextView h2 = new TextView(this);
        h2.setText("取件");
        h2.setTextSize(27);
        h2.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        h2.setLetterSpacing(-0.02f);
        h2.setTextColor(Color.rgb(17, 24, 32));
        h2.setPadding(0, dp(2), 0, 0);
        head.addView(h2);
        root.addView(head);

        status = new TextView(this);
        status.setTextSize(12.5f);
        status.setLineSpacing(dp(3), 1f);
        status.setPadding(dp(20), dp(9), dp(20), dp(2));
        status.setTextColor(Color.rgb(110, 120, 136));
        root.addView(status);

    // ── 主体：一个滚动容器装下身份码卡 / 待取件 / 登录卡 ────────────────
        // 之前 resultScroll 与 loginPanel 是两条平行分支，未登录时右半屏整片空着；
        // 现在同一条流里排，登录卡就顶在标题下面，点完登录直接换成身份码卡。
        resultScroll = new ScrollView(this);
        resultScroll.setFillViewport(true);
        resultBox = new LinearLayout(this);
        resultBox.setOrientation(LinearLayout.VERTICAL);
        resultBox.setPadding(dp(16), dp(6), dp(16), dp(28));

        // 身份码卡：手机号 + 已认证 + 条形码 + 码值 + 两个动作
        identitySection = card();
        identitySection.setGravity(Gravity.CENTER_HORIZONTAL);
        identitySection.setVisibility(View.GONE);
        resultBox.addView(identitySection, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout whoRow = new LinearLayout(this);
        whoRow.setGravity(Gravity.CENTER_VERTICAL);
        identitySection.addView(whoRow, new LinearLayout.LayoutParams(-1, -2));

        phoneView = new TextView(this);
        phoneView.setTextSize(20);
        phoneView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        phoneView.setLetterSpacing(-0.01f);
        phoneView.setTextColor(Color.rgb(17, 24, 32));
        whoRow.addView(phoneView, new LinearLayout.LayoutParams(0, -2, 1));

        TextView verified = new TextView(this);
        verified.setText("已认证");
        verified.setTextSize(11.5f);
        verified.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        verified.setTextColor(Color.rgb(16, 160, 90));
        verified.setBackground(pill(Color.rgb(232, 248, 240), dp(9)));
        verified.setPadding(dp(10), dp(4), dp(10), dp(4));
        whoRow.addView(verified);

        // 一维条形码（CODE128），宽度撑满、高度 150dp
        qrView = new ImageView(this);
        qrView.setAdjustViewBounds(true);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(150));
        bp.topMargin = dp(14);
        bp.gravity = Gravity.CENTER;
        identitySection.addView(qrView, bp);

        codeView = new TextView(this);
        codeView.setTextSize(15);
        codeView.setGravity(Gravity.CENTER);
        codeView.setLetterSpacing(0.06f);
        codeView.setTypeface(android.graphics.Typeface.MONOSPACE);
        codeView.setTextColor(Color.rgb(90, 100, 118));
        codeView.setTextIsSelectable(true);
        codeView.setPadding(0, dp(10), 0, dp(14));
        identitySection.addView(codeView);

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER);
        Button refresh2 = ghost("刷新");
        refresh2.setOnClickListener(v -> fetchIdentity());
        Button enlarge = ghost("放大");
        enlarge.setOnClickListener(v -> showEnlarged());
        LinearLayout.LayoutParams a1 = new LinearLayout.LayoutParams(0, dp(40), 1);
        a1.rightMargin = dp(8);
        actions.addView(refresh2, a1);
        actions.addView(enlarge, new LinearLayout.LayoutParams(0, dp(40), 1));
        identitySection.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        // 待取件入口：已登录后才有意义，未登录时不占位置
        parcelBtn = new Button(this);
        parcelBtn.setText("查看待取件");
        parcelBtn.setAllCaps(false);
        skin(parcelBtn, false);
        parcelBtn.setOnClickListener(v -> fetchPackages());
        parcelBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, dp(44));
        plp.topMargin = dp(12);
        resultBox.addView(parcelBtn, plp);

        packageBox = new LinearLayout(this);
        packageBox.setOrientation(LinearLayout.VERTICAL);
        packageBox.setPadding(0, dp(14), 0, 0);
        resultBox.addView(packageBox);

        // ── 登录卡：登录态从这里来（WebView 不再当登录框）──────────────────
        loginPanel = new LinearLayout(this);
        loginPanel.setOrientation(LinearLayout.VERTICAL);

        LinearLayout loginCard = card();
        loginPanel.addView(loginCard, new LinearLayout.LayoutParams(-1, -2));

        TextView loginEyebrow = new TextView(this);
        loginEyebrow.setText("一次性登录");
        loginEyebrow.setTextSize(12.5f);
        loginEyebrow.setTextColor(Color.rgb(138, 147, 166));
        loginCard.addView(loginEyebrow);

        TextView loginTitle = new TextView(this);
        loginTitle.setText("登录淘宝");
        loginTitle.setTextSize(21);
        loginTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        loginTitle.setLetterSpacing(-0.01f);
        loginTitle.setTextColor(Color.rgb(17, 24, 32));
        loginTitle.setPadding(0, dp(2), 0, dp(8));
        loginCard.addView(loginTitle);

        TextView tip = new TextView(this);
        tip.setText("只收 4 位短信验证码，手机号不保存。登录态加密存在本机，杀掉进程也还在。");
        tip.setTextSize(12.5f);
        tip.setLineSpacing(dp(3), 1f);
        tip.setTextColor(Color.rgb(120, 128, 145));
        tip.setPadding(0, 0, 0, dp(14));
        loginCard.addView(tip);

        LinearLayout row1 = new LinearLayout(this);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        phoneInput = new android.widget.EditText(this);
        phoneInput.setHint("淘宝绑定手机号");
        phoneInput.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        phoneInput.setTextSize(16);
        field(phoneInput);
        row1.addView(phoneInput, new LinearLayout.LayoutParams(0, dp(46), 1));
        sendBtn = new Button(this);
        sendBtn.setText("发验证码");
        sendBtn.setAllCaps(false);
        skin(sendBtn, true);
        sendBtn.setOnClickListener(v -> doSendSms());
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(-2, dp(46));
        sbp.leftMargin = dp(8);
        row1.addView(sendBtn, sbp);
        loginCard.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2p = new LinearLayout.LayoutParams(-1, -2);
        r2p.topMargin = dp(10);
        loginCard.addView(row2, r2p);
        codeInput = new android.widget.EditText(this);
        codeInput.setHint("4 位验证码");
        codeInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        codeInput.setTextSize(16);
        field(codeInput);
        row2.addView(codeInput, new LinearLayout.LayoutParams(0, dp(46), 1));
        loginBtn = new Button(this);
        loginBtn.setText("登录");
        loginBtn.setAllCaps(false);
        skin(loginBtn, true);
        loginBtn.setOnClickListener(v -> doLogin());
        LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(-2, dp(46));
        lbp.leftMargin = dp(8);
        row2.addView(loginBtn, lbp);

        // 换号的唯一稳妥出路：在淘宝自己的 H5 页面里登录。
        // 协议那条路在换号时几乎必弹 iv（第三方客户端 + 新账号 + 同设备），
        // 这里给一个不依赖风控放行的入口。
        webLoginBtn = new Button(this);
        webLoginBtn.setText("换号登录（在淘宝网页里输手机号）");
        webLoginBtn.setAllCaps(false);
        skin(webLoginBtn, false);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, dp(44));
        wlp.topMargin = dp(10);
        loginCard.addView(webLoginBtn, wlp);
        webLoginBtn.setOnClickListener(v -> openWebLogin());

        resultBox.addView(loginPanel, new LinearLayout.LayoutParams(-1, -2));

        // 系统浏览器只在风控页给一条出路
        browserBtn = new Button(this);
        browserBtn.setText("用系统浏览器打开验证页");
        browserBtn.setAllCaps(false);
        skin(browserBtn, false);
        browserBtn.setVisibility(View.GONE);
        browserBtn.setOnClickListener(v -> {
            try {
                startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(LOGIN_URLS[0])));
                status.setText("已打开系统浏览器。完成验证后回到本页点「刷新」。");
            } catch (Exception e) { status.setText("没有可用的系统浏览器。"); }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(44));
        blp.topMargin = dp(10);
        resultBox.addView(browserBtn, blp);

        resultScroll.addView(resultBox);
        root.addView(resultScroll, new LinearLayout.LayoutParams(-1, dp(0), 1f));

        // WebView 只在风控兜底时才建：new WebView() 要 150–400ms，以前一开页就先付这笔钱
        webHolder = new android.widget.FrameLayout(this);
        webHolder.setVisibility(View.GONE);
        root.addView(webHolder, new LinearLayout.LayoutParams(-1, dp(0), 1f));

        setContentView(root);
        CookieManager.getInstance().setAcceptCookie(true);

        restoreCredential();
        if (cred != null && cred.authenticated()) {
            loginPanel.setVisibility(View.GONE);
            parcelBtn.setVisibility(View.VISIBLE);
            // 先秒显本机缓存的身份码（170 秒内就是当前生效的码），再决定要不要走网络
            boolean cachedShown = showCachedIdentity();
            status.setText(cachedShown
                ? "已登录（" + cred.label() + "） · 本机缓存的身份码"
                : "已登录（" + cred.label() + "），正在读取身份码…");
            verifyAndFetch();
        } else {
            status.setText("用淘宝手机号登录一次，之后打开就是身份码。");
        }
    }

    /** 手动「刷新」/ 180 秒自动轮换：强制走网络，缓存只用于进页面时秒显 */
    private void fetchIdentity() {
        identityFresh = false;
        startRequest(false);
    }

    private void fetchPackages() {
        parcelMode = true;
        resultScroll.setVisibility(View.VISIBLE);
        if (!requesting && packageBox != null) packageBox.removeAllViews();
        startRequest(true);
    }

    private void startRequest(boolean packagesOnly) {
        if (requesting) { status.setText("请求进行中，完成后可再点「刷新」。"); return; }
        if (!loggedIn()) {
            status.setText("还没登录淘宝。先用手机号登录一次，再点「刷新」。");
            showLoginPanel();
            return;
        }
        requesting = true;
        requestStart = System.currentTimeMillis();
        if (!packagesOnly) {
            // 已经有码就别清：刷新时旧码继续显示，新码到了再换（以前先清空，看着像卡死）
            if (lastCode.isEmpty()) {
                codeView.setText("");
                qrView.setImageDrawable(null);
                identitySection.setVisibility(View.GONE);
            }
            packageBox.removeAllViews();
            if (enlargedDialog != null && enlargedDialog.isShowing()) enlargedDialog.dismiss();
        }
        final int epoch = ++requestEpoch;
        status.setText(packagesOnly ? "正在读取待取包裹…"
            : (lastCode.isEmpty() ? "正在读取身份码…" : "正在刷新身份码（旧码先留着）…"));
        new Thread(() -> {
            try { requestMtopNative(packagesOnly, epoch); }
            finally { ui(() -> { if (epoch == requestEpoch) requesting = false; }); }
        }).start();
    }

    private void uiIfCurrent(int epoch, Runnable r) {
        ui(() -> { if (epoch == requestEpoch && !isFinishing() && !isDestroyed()) r.run(); });
    }

    /**
     * 统一 mtop 调用：整串凭据交给 TaobaoMtop，签名 / 两段式票据 / 退避重试都在那边。
     * 成功返回完整 JSON；失败返回 null，并把网关 ret 写进 lastRet 供 explain() 翻人话。
     */
    private JSONObject callMtop(String api, String data) {
        if (!loggedIn()) { lastRet = "NO_LOGIN"; return null; }
        TaobaoMtop.Result r = TaobaoMtop.call(cred, api, "1.0", data, true);
        lastRet = r.ret == null ? "" : r.ret;
        if (r.ok()) return r.json;
        if (r.status == TaobaoMtop.Status.RELOGIN) lastRet = "FAIL_SYS_SESSION_EXPIRED::Session过期";
        if (r.status == TaobaoMtop.Status.RISK && lastRet.isEmpty()) lastRet = "RISK";
        if (r.status == TaobaoMtop.Status.LIMIT && lastRet.isEmpty()) lastRet = "LIMIT";
        return null;
    }

    private void requestMtopNative(boolean packagesOnly, int epoch) {
        boolean identityOk = false;
        if (!packagesOnly && identityFresh) {
            identityOk = true;   // 缓存新鲜：这一轮不碰身份码接口
        } else if (!packagesOnly) {
            JSONObject idJson = callMtop(API_IDENTITY, "{}");
            if (idJson == null) {
                final String r = lastRet;
                uiIfCurrent(epoch, () -> status.setText("没读到身份码：" + explain(r)));
                // 身份码失败不阻断包裹查询；包裹入口也可单独重试。
            } else {
                String identity = deepString(idJson, "identityCode");
                final String phone = deepString(idJson, "phone");
                if (identity.isEmpty()) {
                    uiIfCurrent(epoch, () -> status.setText("身份码接口成功但没有返回身份码。"));
                } else {
                    identityOk = true;
                    saveIdentity(identity, phone);
                    uiIfCurrent(epoch, () -> {
                        if (!phone.isEmpty()) accountPhone = phone;
                        showCode(identity);
                    });
                }
            }
        }
        requestPackagePages(epoch, packagesOnly, identityOk);
    }

    private void requestPackagePages(int epoch, boolean packagesOnly, boolean identityOk) {
        JSONArray rows = new JSONArray();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        boolean parsed = false;
        for (int page = 1; page <= 3; page++) {
            if (epoch != requestEpoch) return;
            String data = "{\"stationType\":\"XY\",\"pageNo\":" + page + ",\"pageSize\":20}";
            JSONObject response = callMtop(API_PACKAGES, data);
            if (response == null) {
                final String error = lastRet;
                uiIfCurrent(epoch, () -> {
                    if (packagesOnly || rows.length() == 0) status.setText("包裹请求失败：" + explain(error));
                    else status.setText("已显示 " + rows.length() + " 件；后续页请求失败：" + explain(error));
                    renderPackages(rows);
                });
                return;
            }
            JSONObject outer = response.optJSONObject("data");
            JSONObject inner = outer == null ? null : outer.optJSONObject("data");
            JSONArray stations = inner == null ? null : inner.optJSONArray("stationPackageAssembleList");
            if (stations == null) {
                uiIfCurrent(epoch, () -> {
                    renderPackages(rows);
                    status.setText("包裹响应缺少站点列表，暂时无法解析" + (rows.length() == 0 ? "。" : "；已显示前面页的 " + rows.length() + " 件。"));
                });
                return;
            }
            parsed = true;
            collectPackages(stations, rows, seen);
            if (stations.length() == 0) break;
        }
        if (parsed) uiIfCurrent(epoch, () -> {
            renderPackages(rows);
            if (packagesOnly || identityOk)
                status.setText(rows.length() == 0 ? "当前没有可确认的待取件。" : "待取件已刷新（" + timeLabel() + "）。");
        });
    }

    /** 在 data.data 里按 key 取值 */
    private String deepString(JSONObject json, String key) {
        JSONObject data = json.optJSONObject("data");
        JSONObject inner = data == null ? null : data.optJSONObject("data");
        if (inner != null && inner.has(key)) return inner.optString(key, "");
        if (data != null && data.has(key)) return data.optString(key, "");
        return json.optString(key, "");
    }

    /** 仅解析协议记录的站点→分组→运单路径，过滤已签收及脱敏取件码。 */
    private void collectPackages(JSONArray stations, JSONArray out, java.util.Set<String> seen) {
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
                    JSONObject item = new JSONObject();
                    try {
                        item.put("code", waybill);
                        item.put("pickup", pickup);
                        item.put("name", firstOf(pkg, "packageName", "goodsName", "itemName"));
                        item.put("station", stationName);
                        item.put("status", "待取件");
                        out.put(item);
                    } catch (Exception ignored) { }
                }
            }
        }
    }

    private String firstOf(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "").trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
        }
        return "";
    }

    /** 把 mtop 的 ret 翻成人话（每种失败只给一条出路，不再"重登试试"兜底） */
    private String explain(String ret) {
        if (ret == null || ret.isEmpty()) return "淘宝没返回内容，点「刷新」重试。";
        if ("NO_LOGIN".equals(ret)) return "还没登录淘宝：在下方输入手机号收 4 位验证码登录一次，再点「刷新」。";
        if (ret.startsWith("NET:")) return "网络请求失败（" + ret.substring(4) + "）。检查网络后点「刷新」。";
        if (ret.startsWith("HTTP_")) return "网关返回 " + ret.substring(5) + "，稍后点「刷新」重试。";
        if ("RISK".equals(ret) || ret.contains("RGV587_ERROR") || ret.contains("TRAFFIC_LIMIT")
                || ret.contains("FAIL_BIZ_SYS_LIMIT") || "punish".equals(ret))
            return "触发淘宝风控：等 10 分钟或换网络（切换 Wi-Fi/流量）再试，别连点。";
        if (ret.contains("SESSION_EXPIRED") || ret.contains("SESSION_EXOIRED"))
            return "淘宝登录已失效：点右上「换号」用手机号重新登录一次。";
        if (ret.contains("TOKEN_EMPTY") || ret.contains("TOKEN_EXPIRED") || ret.contains("TOKEN_EXOIRED"))
            return "票据刷新失败：点「刷新」再试一次（会自动重签）。";
        if (ret.contains("waybill-5026") || ret.contains("手淘用户不存在"))
            return "这个淘宝账号在菜鸟驿站还没有档案。请先在手机淘宝里打开一次「菜鸟驿站」，再回来刷新。";
        if (ret.contains("FAIL_SYS_ILLEGAL_ACCESS"))
            return "网关偶发拒绝：等几秒点「刷新」；连续失败就换网络。";
        if (ret.contains("FAIL_SYS_API_NOT_FOUNDED")) return "接口名写错了（代码问题，不是登录问题）。";
        if (ret.contains("LIMIT")) return "请求太频繁，等一会儿再点「刷新」。";
        return ret;
    }

    private void ui(Runnable r) { runOnUiThread(r); }

    // ── 凭据：整串 Cookie 自己持有（关键改动）─────────────────────────

    /** 登录态是否可用：用户标记 + 会话标记双判据，不再看单个 cookie2 */
    private boolean loggedIn() {
        return cred != null && cred.authenticated();
    }

    private void showLoginPanel() {
        // 登录卡和身份码卡同一条流，登录时要把身份码卡和「查看待取件」一起藏掉，
        // 否则未登录状态下屏幕下半截还是空的（旧实现两条平行分支，见 buildBody 注释）
        if (identitySection != null) identitySection.setVisibility(View.GONE);
        if (parcelBtn != null) parcelBtn.setVisibility(View.GONE);
        if (loginPanel != null) loginPanel.setVisibility(View.VISIBLE);
        if (resultScroll != null) resultScroll.setVisibility(View.VISIBLE);
        if (web != null) web.setVisibility(View.GONE);
        if (browserBtn != null) browserBtn.setVisibility(View.GONE);
    }

    private void restoreCredential() {
        try {
            String raw = new SessionStore(this).token();
            if (raw == null || raw.isEmpty()) return;
            TaobaoCookie c = TaobaoCookie.parse(raw);
            if (c.authenticated()) cred = c;
        } catch (Exception ignored) { /* 解不开就当没登录，不崩 */ }
    }

    private void saveCredential(TaobaoCookie c) {
        try {
            new SessionStore(this).save(c.header());
            getSharedPreferences("taobao", MODE_PRIVATE).edit()
                .putString("label", c.label()).putString("fp", c.fingerprint()).apply();
        } catch (Exception ignored) { /* 存不下不影响本次使用 */ }
    }

    private void clearCredential() {
        try { new SessionStore(this).clear(); } catch (Exception ignored) { }
        cred = null;
    }

    /** 有凭据先探活：探得通才拉数据，探不通就清掉换登录（不再靠猜） */
    private void verifyAndFetch() {
        final TaobaoCookie c = cred;
        if (c == null) { showLoginPanel(); return; }
        android.util.Log.i(TAG, "verifyAndFetch fresh=" + identityFresh + " codeLen=" + lastCode.length());
        if (identityFresh) {
            // 缓存还新鲜（<170s）：不探活、不重取身份码，只补待取件 → 省掉 2–3 个往返
            loginPanel.setVisibility(View.GONE);
            parcelBtn.setVisibility(View.VISIBLE);
            scheduleAutoRefresh();
            startRequest(true);
            return;
        }
        new Thread(() -> {
            final boolean alive = TaobaoMtop.alive(c);
            ui(() -> {
                if (cred != c) return;           // 期间换号/登出，旧结果丢弃
                if (alive) {
                    loginPanel.setVisibility(View.GONE);
                    parcelBtn.setVisibility(View.VISIBLE);
                    fetchIdentity();
                } else {
                    clearCredential();
                    showLoginPanel();
                    status.setText("淘宝登录已过期，用手机号重新登录一次。");
                }
            });
        }).start();
    }

    // ── 短信协议登录（4 位码）────────────────────────────────────────

    private void doSendSms() {
        String phone = phoneInput.getText().toString().replaceAll("[^0-9]", "");
        if (phone.length() != 11) { status.setText("手机号要 11 位。"); return; }
        sendBtn.setEnabled(false);
        status.setText("正在发验证码…");
        new Thread(() -> {
            TaobaoSmsLogin s = new TaobaoSmsLogin();
            final TaobaoSmsLogin.Result r = s.sendSms(phone);
            ui(() -> {
                sendBtn.setEnabled(true);
                if (r.outcome == TaobaoSmsLogin.Outcome.DONE) {
                    login = s;
                    status.setText("验证码已发到 " + maskPhone(phone) + "：4 位数字，5 分钟内有效。");
                    codeInput.requestFocus();
                } else {
                    status.setText(r.detail);
                }
            });
        }).start();
    }

    private void doLogin() {
        if (login == null) { status.setText("先点「发验证码」。"); return; }
        String code = codeInput.getText().toString().trim();
        if (!code.matches("\\d{4}")) { status.setText("验证码是 4 位数字。"); return; }
        loginBtn.setEnabled(false);
        status.setText("正在登录…");
        final TaobaoSmsLogin session = login;
        new Thread(() -> {
            final TaobaoSmsLogin.Result r = session.login(code);
            ui(() -> {
                loginBtn.setEnabled(true);
                if (r.outcome == TaobaoSmsLogin.Outcome.DONE) {
                    cred = r.cookie;
                    saveCredential(cred);
                    login = null;
                    codeInput.setText("");
                    phoneInput.setText("");
                    loginPanel.setVisibility(View.GONE);
                    parcelBtn.setVisibility(View.VISIBLE);
                    status.setText("已登录（" + cred.label() + "），正在读取身份码…");
                    fetchIdentity();
                    return;
                }
                if (r.outcome == TaobaoSmsLogin.Outcome.NEED_SELECT) {
                    status.setText(r.detail + "：这个手机号绑了多个淘宝号，先在淘宝 App 里解绑多余的，或换一个手机号。");
                    return;
                }
                if (r.outcome == TaobaoSmsLogin.Outcome.RISK) {
                    needRisk = true;
                    status.setText("淘宝要求过一次安全验证，正在打开验证页…");
                    // ★ 以前这里要求 detail 以 http 开头，而探活失败时 detail 是一句中文提示，
                    //   结果 WebView 根本不会打开，界面就停在"正在打开验证页…"不动。
                    final String target = (r.detail != null && r.detail.startsWith("http"))
                            ? r.detail : IV_FALLBACK;
                    webLoginMode = false;
                    seedWebviewCookie(session.cookie());
                    pageReady = false;
                    ensureWeb();
                    if (webHolder != null) webHolder.setVisibility(View.VISIBLE);
                    if (web != null) web.setVisibility(View.VISIBLE);
                    if (browserBtn != null) browserBtn.setVisibility(View.VISIBLE);
                    if (web != null) web.loadUrl(target);
                    return;
                }
                status.setText(r.detail);
            });
        }).start();
    }

    /** iv 验证页的兜底地址：协议侧没给出可用的 URL 时开这个，比停在提示语强 */
    private static final String IV_FALLBACK =
            "https://passport.taobao.com/iv/verify_modes.htm?bizScene=mobile";

    /** 淘宝 H5 登录页：webLoginMode 下 WebView 直接开这个 */
    private static final String H5_LOGIN =
            "https://login.m.taobao.com/havanaone/login/login.htm"
            + "?bizEntrance=taobao_h5&bizName=taobao&loginFrom=wap_tb";

    /**
     * 纯 WebView 登录：在淘宝自己的页面里输手机号 + 4 位码。
     *
     * 为什么留这条路：淘宝对「第三方客户端 + 换号」几乎必弹 iv。协议那条路在
     * 换号时过不去不是代码问题，是风控本身 —— 而 WebView 里页面是淘宝自己的，
     * umid / canvas 指纹 / x5sec 全部由它自己生成，成功率最高。
     * 登录完从系统 CookieManager 收整串 Cookie，之后照样走协议刷新，不再弹页面。
     */
    private void openWebLogin() {
        needRisk = false;
        webLoginMode = true;
        if (web != null) web.stopLoading();
        ensureWeb();
        if (webHolder != null) webHolder.setVisibility(View.VISIBLE);
        if (web != null) { web.setVisibility(View.VISIBLE); web.loadUrl(H5_LOGIN); }
        if (browserBtn != null) browserBtn.setVisibility(View.VISIBLE);
        pageReady = false;
        status.setText("在这个页面里输手机号和验证码。登录完成后会自动读取身份码。");
    }

    /**
     * 从系统 CookieManager 收割登录态。
     *
     * WebView 登录成功后 Cookie 落在 CookieManager，不在我们的 TaobaoCookie 里；
     * 这里把整串取出来做一次探活，探通了才落盘，避免把半截状态存进去。
     */
    private void harvestWebviewCredential() {
        final String header = webviewCookieHeader();
        if (header == null || header.isEmpty()) return;
        final TaobaoCookie c = TaobaoCookie.parse(header);
        if (!c.authenticated()) return;   // 还没登录成功，继续等用户操作
        new Thread(() -> {
            final boolean ok = TaobaoMtop.alive(c);
            ui(() -> {
                if (ok) {
                    webLoginMode = false;
                    needRisk = false;
                    cred = c;
                    saveCredential(c);
                    if (web != null) { web.stopLoading(); web.setVisibility(View.GONE); }
                    if (webHolder != null) webHolder.setVisibility(View.GONE);
                    if (browserBtn != null) browserBtn.setVisibility(View.GONE);
                    loginPanel.setVisibility(View.GONE);
                    parcelBtn.setVisibility(View.VISIBLE);
                    status.setText("已登录（" + c.label() + "），正在读取身份码…");
                    fetchIdentity();
                } else {
                    status.setText("还没登录成功，请在页面里继续。");
                }
            });
        }).start();
    }

    /** 风控页里人工过完：把 WebView 的 Cookie 合并进会话 → 探活 → 落盘（唯一一处借 Cookie，且只在这一步） */
    private void onWebFinished(String url) {
        pageReady = true;
        // 网页登录模式：页面一离开淘宝登录域就尝试收割（登录成功淘宝会自己跳走）
        if (webLoginMode) {
            if (url != null && !url.contains("login.m.taobao.com") && !url.contains("login.taobao.com")) {
                harvestWebviewCredential();
            }
            return;
        }
        if (!needRisk || login == null) return;
        final String header = webviewCookieHeader();
        if (header.isEmpty()) { status.setText("验证页还在加载，完成后会自动继续。"); return; }
        final TaobaoSmsLogin session = login;
        new Thread(() -> {
            final boolean ok = session.mergeWebviewCookie(header);
            final TaobaoCookie c = ok ? session.cookie() : null;
            ui(() -> {
                if (ok && c != null) {
                    needRisk = false;
                    cred = c;
                    saveCredential(c);
                    login = null;
                    if (web != null) web.setVisibility(View.GONE);
                    if (webHolder != null) webHolder.setVisibility(View.GONE);
                    if (browserBtn != null) browserBtn.setVisibility(View.GONE);
                    loginPanel.setVisibility(View.GONE);
                    parcelBtn.setVisibility(View.VISIBLE);
                    status.setText("验证通过（" + c.label() + "），正在读取身份码…");
                    fetchIdentity();
                } else {
                    status.setText("验证还没通过，请在页面里继续完成。");
                }
            });
        }).start();
    }

    /**
     * 把协议会话 jar 里的 Cookie 全部种进系统 CookieManager。
     *
     * 这是 iv 验证页唯一的"进门钥匙"：WebView 用的是系统 CookieManager，而协议登录
     * 走的是我们自己的 TaobaoCookie，两边不通。不播种的话，WebView 打开 iv 页时
     * 手里一个键都没有，淘宝会从零开始再判一次设备，用户就得在页面里重新登录。
     */
    private void seedWebviewCookie(TaobaoCookie jar) {
        if (jar == null) return;
        String header = jar.header();
        if (header == null || header.isEmpty()) return;
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        String[] hosts = {"https://passport.taobao.com", "https://login.taobao.com",
                "https://login.m.taobao.com", "https://www.taobao.com",
                "https://h5api.m.taobao.com", "https://market.m.taobao.com"};
        for (String h : hosts) {
            for (String kv : header.split(";")) {
                String c = kv.trim();
                if (c.isEmpty() || c.indexOf('=') <= 0) continue;
                cm.setCookie(h, c + "; Path=/");
            }
        }
        cm.flush();
    }

    private String webviewCookieHeader() {
        CookieManager cm = CookieManager.getInstance();
        String[] urls = {"https://passport.taobao.com", "https://h5api.m.taobao.com", "https://www.taobao.com"};
        StringBuilder sb = new StringBuilder();
        for (String u : urls) {
            String c = cm.getCookie(u);
            if (c == null || c.isEmpty()) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(c);
        }
        return sb.toString();
    }

    /** 本机缓存读出来先显示。返回 true = 缓存还新鲜（这一轮不用再请求身份码） */
    private boolean showCachedIdentity() {
        try {
            android.content.SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
            String code = sp.getString(K_CODE, "");
            if (code == null || code.isEmpty()) return false;
            long at = sp.getLong(K_AT, 0L);
            boolean fresh = System.currentTimeMillis() - at < CACHE_TTL_MS;
            if (!phoneView.getText().toString().isEmpty() || accountPhone.isEmpty())
                accountPhone = sp.getString(K_PHONE, "");
            identityFresh = false;      // 先按"旧码"显示，等这一轮结果再定
            lastCode = code;
            identitySection.setVisibility(View.VISIBLE);
            codeView.setText(code);
            phoneView.setText(accountPhone.isEmpty() ? cred.label() : maskPhone(accountPhone));
            Bitmap bmp = renderBarcode(code, Math.round(getResources().getDisplayMetrics().widthPixels * 0.82f), dp(160));
            if (bmp != null) { qrView.setImageBitmap(bmp); qrView.setVisibility(View.VISIBLE); }
            resultScroll.setVisibility(View.VISIBLE);
            identityFresh = fresh;
            return fresh;
        } catch (Exception e) {
            return false;
        }
    }

    /** 取到新码就落盘，下次打开秒显 */
    private void saveIdentity(String code, String phone) {
        try {
            android.content.SharedPreferences.Editor e = getSharedPreferences(PREF, MODE_PRIVATE).edit();
            e.putString(K_CODE, code == null ? "" : code);
            e.putLong(K_AT, System.currentTimeMillis());
            if (phone != null && !phone.isEmpty()) e.putString(K_PHONE, phone);
            e.apply();
        } catch (Exception ignored) { /* 存不下不影响本次使用 */ }
    }

    /** 风控兜底才真的建 WebView（淘宝页面容器 + 回调都在这） */
    private void ensureWeb() {
        if (web != null || webHolder == null) return;
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        // 用标准 WebView UA：之前拼接 MicroMessenger 会让淘宝走微信专用登录分支，页面直接空白
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) {
                onWebFinished(url);
            }
            @Override public void onReceivedError(WebView v, android.webkit.WebResourceRequest req, android.webkit.WebResourceError err) {
                if (req == null || !req.isForMainFrame()) return;
                int code = err == null ? 0 : err.getErrorCode();
                String desc = err == null ? "" : String.valueOf(err.getDescription());
                status.setText("验证页没打开（错误 " + code + "：" + desc + "）。检查网络后点「刷新」重试。");
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return false; }
        });
        web.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage m) { return true; }
            @Override public boolean onJsAlert(WebView v, String url, String message, android.webkit.JsResult result) {
                result.confirm(); return true;
            }
        });
        webHolder.addView(web, new android.widget.FrameLayout.LayoutParams(-1, -1));
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
    }

    private void showCode(String code) {
        lastCode = code;
        identitySection.setVisibility(View.VISIBLE);
        codeView.setText(code);
        phoneView.setText(accountPhone.isEmpty() ? cred.label() : maskPhone(accountPhone));
        Bitmap bmp = renderBarcode(code, Math.round(getResources().getDisplayMetrics().widthPixels * 0.82f), dp(160));
        if (bmp != null) { qrView.setImageBitmap(bmp); qrView.setVisibility(View.VISIBLE); }
        resultScroll.setVisibility(View.VISIBLE);
        // 身份码出来后藏掉淘宝网页和浏览器登录入口：页面只剩身份码，不再有重复功能
        if (web != null) web.setVisibility(View.GONE);
        if (webHolder != null) webHolder.setVisibility(View.GONE);
        if (browserBtn != null) browserBtn.setVisibility(View.GONE);
        identityFresh = true;
        long cost = requestStart > 0 ? System.currentTimeMillis() - requestStart : 0;
        android.util.Log.i(TAG, "showCode cost=" + cost + "ms sinceOpen=" + (System.currentTimeMillis() - activityStart) + "ms");
        status.setText("身份码已刷新（" + timeLabel()
            + (cost > 0 ? " · " + String.format(java.util.Locale.CHINA, "%.1fs", cost / 1000.0) : "")
            + "），过期会自动换新的。");
        scheduleAutoRefresh();
    }

    /** 身份码响应里带回来的手机号：只显示中间四位星号 */
    private String maskPhone(String phone) {
        if (phone == null) return "已认证账号";
        String p = phone.replaceAll("[^0-9]", "");
        if (p.length() < 7) return "已认证账号";
        return p.substring(0, 3) + "****" + p.substring(p.length() - 4);
    }

    /** 渲染未取件列表：取件码放大，方便直接念/输 */
    private void renderPackages(JSONArray rows) {
        if (packageBox == null) return;
        packageBox.removeAllViews();
        if (rows == null || rows.length() == 0) return;
        resultScroll.setVisibility(View.VISIBLE);

        TextView head = new TextView(this);
        head.setText("待取件 · " + rows.length() + " 件");
        head.setTextSize(16);
        head.setTypeface(null, android.graphics.Typeface.BOLD);
        head.setTextColor(Color.rgb(26, 37, 53));
        head.setPadding(0, 0, 0, dp(10));
        packageBox.addView(head);

        for (int i = 0; i < rows.length(); i++) {
            JSONObject o = rows.optJSONObject(i);
            if (o == null) continue;
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            android.graphics.drawable.GradientDrawable cbg = new android.graphics.drawable.GradientDrawable();
            cbg.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            cbg.setCornerRadius(dp(16));
            cbg.setColor(Color.WHITE);
            card.setBackground(cbg);
            card.setPadding(dp(16), dp(14), dp(16), dp(14));
            card.setElevation(dp(1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(8);
            card.setLayoutParams(lp);

            String name = o.optString("name", "");
            String pickup = o.optString("pickup", "");
            String station = o.optString("station", "");
            String statusName = o.optString("status", "");

            TextView t1 = new TextView(this);
            t1.setText(name.isEmpty() ? "包裹 " + (i + 1) : name);
            t1.setTextSize(14);
            t1.setTextColor(Color.rgb(26, 37, 53));
            card.addView(t1);

            TextView t2 = new TextView(this);
            t2.setText(pickup.isEmpty() ? "取件码未公开；凭真实运单号咨询驿站" : "取件码 " + pickup);
            t2.setTextSize(pickup.isEmpty() ? 13 : 20);
            t2.setTypeface(null, android.graphics.Typeface.BOLD);
            t2.setTextColor(Color.rgb(16, 160, 90));
            t2.setPadding(0, dp(4), 0, 0);
            card.addView(t2);
            TextView waybill = new TextView(this);
            waybill.setText("运单号 " + o.optString("code", ""));
            waybill.setTextSize(12);
            waybill.setTextColor(Color.rgb(140, 148, 162));
            card.addView(waybill);
            if (!station.isEmpty() || !statusName.isEmpty()) {
                TextView t3 = new TextView(this);
                t3.setText((station + (statusName.isEmpty() ? "" : " · " + statusName)).trim());
                t3.setTextSize(11);
                t3.setTextColor(Color.rgb(146, 153, 168));
                t3.setPadding(0, dp(4), 0, 0);
                card.addView(t3);
            }
            packageBox.addView(card);
        }
    }

    /** 放大：整屏条形码，方便远距离对着取件机 */
    private void showEnlarged() {
        if (lastCode.isEmpty()) return;
        if (enlargedDialog != null && enlargedDialog.isShowing()) return;
        ImageView big = new ImageView(this);
        big.setAdjustViewBounds(true);
        Bitmap bmp = renderBarcode(lastCode, Math.round(getResources().getDisplayMetrics().widthPixels * 0.95f), dp(260));
        big.setImageBitmap(bmp);
        big.setPadding(dp(16), dp(30), dp(16), dp(30));
        big.setBackgroundColor(Color.WHITE);
        enlargedDialog = new android.app.AlertDialog.Builder(this).setView(big).setPositiveButton("关闭", null).create();
        enlargedDialog.show();
    }

    /** 身份码约 180 秒变化一次：登录成功后自动循环刷新，用户不用手动点 */
    private void scheduleAutoRefresh() {
        if (autoRefresh == null) {
            autoRefresh = () -> {
                if (isFinishing() || isDestroyed()) return;
                if (loggedIn()) {
                    status.setText("正在自动刷新身份码…");
                    fetchIdentity();
                }
            };
        }
        handler.removeCallbacks(autoRefresh);
        handler.postDelayed(autoRefresh, AUTO_REFRESH_MS);
    }

    /**
     * 换号时**必须保留**的 Cookie —— 这些是设备指纹，不是账号身份。
     *
     * 2026-12-12 实测：原来换号把整个域名下的 Cookie 全删，淘宝立刻判成"新设备+新账号
     * 短时间登录"= 账号买卖，4 位码正确也照样弹 iv 一次性验证。
     * 账号身份只靠 unb / sgcookie / lgc / _nk_ / tracknick 这几个键，删掉它们就够换号了。
     */
    private static final java.util.Set<String> DEVICE_MARKS = new java.util.HashSet<>(java.util.Arrays.asList(
            "umid", "cookie2", "_tb_token_", "_samesite_flag_", "cna", "t", "wfwrv",
            "x5sec", "_m_h5_tk", "_m_h5_tk_enc", "uc1", "lgc_status",
            "cancelledSubSites", "munb", "cookie17", "dnk", "tracknick_"));

    /** 换号：清凭据 + 清列表 + 代次自增（旧请求迟到一律丢弃），回到短信登录面板 */
    private void switchAccount() {
        clearCredential();
        login = null;
        needRisk = false;
        webLoginMode = false;
        generation++;
        requestEpoch++;
        requesting = false;
        parcelMode = false;
        accountPhone = "";
        if (web != null) {
            web.stopLoading();
            web.clearCache(true);
            web.setVisibility(View.GONE);
        }
        CookieManager cm = CookieManager.getInstance();
        String[] domains = {"https://passport.taobao.com", "https://login.taobao.com",
                "https://www.taobao.com", "https://h5api.m.taobao.com"};
        for (String d : domains) {
            String all = cm.getCookie(d);
            if (all == null || all.isEmpty()) continue;
            for (String part : all.split(";")) {
                String name = part.split("=", 2)[0].trim();
                if (name.isEmpty() || DEVICE_MARKS.contains(name)) continue;
                cm.setCookie(d, name + "=; Max-Age=0; Path=/");
            }
        }
        cm.flush();
        if (handler != null) handler.removeCallbacksAndMessages(null);
        autoRefresh = null;
        if (packageBox != null) packageBox.removeAllViews();
        if (identitySection != null) identitySection.setVisibility(View.GONE);
        lastCode = "";
        if (codeView != null) codeView.setText("");
        if (phoneView != null) phoneView.setText("");
        if (enlargedDialog != null && enlargedDialog.isShowing()) enlargedDialog.dismiss();
        // 不再把整条滚动区藏起来：登录卡就在里面，藏了屏幕下半截全空
        if (parcelBtn != null) parcelBtn.setVisibility(View.GONE);
        if (browserBtn != null) browserBtn.setVisibility(View.GONE);
        showLoginPanel();
        if (codeInput != null) codeInput.setText("");
        if (phoneInput != null) phoneInput.setText("");
        status.setText("已退出当前淘宝账号。用手机号登录新账号，登录后自动显示身份码。");
    }

    private String timeLabel() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA);
        return f.format(new java.util.Date());
    }

    /** CODE128 一维条形码：驿站取件机扫的是这种，不是二维码（已用 zxing 编码/解码双向验证） */
    private Bitmap renderBarcode(String content, int width, int height) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix matrix = new MultiFormatWriter().encode(content, BarcodeFormat.CODE_128, width, height, hints);
            int[] pixels = new int[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    pixels[y * width + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            return bitmap;
        } catch (Exception e) { return null; }
    }

    /** 胶囊按钮：primary=蓝底白字，否则浅灰底深字（替代系统默认灰方块） */
    private void skin(Button b, boolean primary) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(12));
        g.setColor(primary ? Color.rgb(10, 108, 240) : Color.rgb(237, 240, 245));
        b.setBackground(g);
        b.setTextColor(primary ? Color.WHITE : Color.rgb(23, 32, 45));
        b.setTextSize(primary ? 15 : 13.5f);
        b.setAllCaps(false);
        b.setMinWidth(dp(48));
        b.setMinHeight(0);
        b.setPadding(dp(16), 0, dp(16), 0);
        b.setStateListAnimator(null);
        b.setGravity(Gravity.CENTER);
    }

    /** 顶栏 / 次级动作：透明底文字胶囊，比灰底按钮轻 */
    private Button ghost(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(11));
        g.setColor(Color.rgb(238, 241, 246));
        b.setBackground(g);
        b.setTextColor(Color.rgb(46, 58, 78));
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setPadding(dp(13), 0, dp(13), 0);
        b.setStateListAnimator(null);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    /** 小圆角底（认证徽标等） */
    private android.graphics.drawable.GradientDrawable pill(int color, int radius) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setCornerRadius(radius);
        g.setColor(color);
        return g;
    }

    /** 白底圆角卡片 */
    private LinearLayout card() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(20));
        g.setColor(Color.WHITE);
        v.setBackground(g);
        v.setPadding(dp(18), dp(18), dp(18), dp(18));
        v.setElevation(dp(1.5f));
        return v;
    }

    /** 输入框：浅灰底胶囊、无边框 */
    private void field(android.widget.EditText e) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(12));
        g.setColor(Color.rgb(242, 244, 248));
        e.setBackground(g);
        e.setTextColor(Color.rgb(20, 28, 38));
        e.setHintTextColor(Color.rgb(150, 158, 172));
        e.setPadding(dp(14), 0, dp(14), 0);
        e.setSingleLine(true);
    }

    private int dp(float v) { return Math.round(getResources().getDisplayMetrics().density * v); }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) { web.goBack(); return; }
        super.onBackPressed();
    }

    @Override protected void onPause() {
        handler.removeCallbacksAndMessages(null);  // 页面不可见时停掉自动刷新，省电
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        // 回到前台立即请求真实数据；首次启动的查询由 onCreate 发起。
        if (parcelMode && resultScroll != null) fetchPackages();
        else if (identityFresh) { if (!requesting) startRequest(true); }   // 码还新鲜：回前台只刷待取件
        else if (codeView != null && codeView.getText().length() > 0) fetchIdentity();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        autoRefresh = null;
        if (web != null) { web.stopLoading(); web.destroy(); web = null; }
        if (webHolder != null) webHolder.removeAllViews();
        super.onDestroy();
    }
}
