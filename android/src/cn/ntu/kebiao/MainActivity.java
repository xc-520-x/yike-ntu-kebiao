package cn.ntu.kebiao;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

/**
 * 净课表 Android 壳。
 *
 * 页面直接来自 APK 内的 assets：file:///android_asset/www/index.html
 * 这条路径已在桌面 Chromium 上用 file:// 实测能完整渲染（课表、倒计时、
 * 当前时间线、深浅色、localStorage 全部正常）。
 *
 * 为什么不用本地 HTTP 服务：要占端口，而 localStorage 按 origin（含端口）隔离，
 * 端口一变课表数据就读不到；端口还会撞上系统保留段。
 *
 * 为什么不用虚拟 https origin：需要 shouldInterceptRequest 拦主框架请求，
 * 不同 WebView 版本行为有差异，多一层风险。
 *
 * file:// + domStorage + allowFileAccess 是 Android WebView 里最稳的组合，
 * 且不需要任何网络权限。
 */
public class MainActivity extends Activity {

    private static final String ROOT = "www";
    private static final String START_URL = "file:///android_asset/" + ROOT + "/index.html";

    private static final int REQ_SCAN = 20;
    private WebView web;
    /** 校园生活原生页是否已经在栈里活着：活着就只把它拉回前台，不再 new 一个（new 就要全量重绘） */
    private volatile boolean lifeWarm;
    /** 给 LifeActivity 留的「落哪个 tab」，它冷启动时自己来取 */
    static volatile String lifePendingTab = "";
    private ValueCallback<Uri[]> filePathCallback;
    private static final int REQ_FILE = 1001;
    private static final int REQ_JW = 1002;
    private static final int REQ_POWER_LOGIN = 1003;
    private static final int REQ_RECHARGE = 1004;
    /** 缴费平台登录请求 id（回到页面时带上，避免旧回调串台） */
    private int pendingPowerLoginId = 0;
    /** 最近一次发起登录的 requestId：MainActivity 被重建后靠它把结果补回页面 */
    private static int lastPowerLoginId = 0;
    private int pendingRechargeId = 0;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 留一个调试口：真机上排查 WebView 里的点击是否真的触发（chrome://inspect / adb forward）
        android.webkit.WebView.setWebContentsDebuggingEnabled(true);

        Window w = getWindow();
        w.setStatusBarColor(Color.parseColor("#FFFFFF"));
        w.setNavigationBarColor(Color.parseColor("#FFFFFF"));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }

        web = new WebView(this);
        web.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        web.setBackgroundColor(Color.parseColor("#F4F6F9"));
        cn.ntu.kebiao.life.PowerLoginActivity.appCtx = getApplicationContext();
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        // file:// 下要让 localStorage 可用，这两项必须开
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // 渲染路径：硬件层 + 离屏预栅格化 + 高渲染优先级，页面首帧和滚动明显更跟手
        web.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null);
        s.setOffscreenPreRaster(true);
        s.setRenderPriority(WebSettings.RenderPriority.HIGH);
        // setMediaPlaybackRequiresUserGesture 连设两次，后者覆盖前者 ——
        // 关掉是为了让宿主的提示音/震动提示不被拦，这里统一成「需要手势」以免后台自播。
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return handleUrl(view, req.getUrl() == null ? null : req.getUrl().toString());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(view, url);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb,
                                             FileChooserParams params) {
                filePathCallback = cb;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });

        // 给网页一个桥：页面上的「教务导入」按钮调这个打开登录页
        web.addJavascriptInterface(new Bridge(), "NTU");

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            cn.ntu.kebiao.life.WebViewUrls.load(web, START_URL);
        }
    }

    /** 真正把生活页送到前台：热的话只 bringToFront，冷的话补一个 Intent */
    private void commitLife(String tab) {
        String t = tab == null ? "" : tab;
        lifePendingTab = t;
        try {
            if (lifeWarm) {
                // 已经活着就别 new：拉起前台 + 只按 tab 局部重建（clone 页栈，保住返回键）
                Intent i = new Intent(this, cn.ntu.kebiao.life.LifeActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                i.putExtra("tab", t);
                startActivity(i);
                return;
            }
            Intent i = new Intent(this, cn.ntu.kebiao.life.LifeActivity.class);
            i.putExtra("tab", t);
            startActivity(i);
            lifeWarm = true;   // 之后同名 Activity 复用，不再冷启动
        } catch (Exception ignored) { }
    }

    /**
     * 校内链接一律留在 WebView 内并改写成 https，外站交给系统浏览器。
     * 校内页面里有 http:// 写法（pay 平台就是 301 http→https），
     * 不改写会被 network_security_config 判成明文而直接 ERR_CLEARTEXT_NOT_PERMITTED。
     */
    private boolean handleUrl(WebView view, String url) {
        if (url == null) return false;
        String secure = cn.ntu.kebiao.life.WebViewUrls.secure(url);
        if (secure.toLowerCase(java.util.Locale.ROOT).contains("ntu.edu.cn")) {
            view.loadUrl(secure);
            return true;
        }
        return openExternally(Uri.parse(url));
    }

    /** JS 桥：只暴露两个方法，不碰文件系统、不执行任意命令 */
    private class Bridge {
        @android.webkit.JavascriptInterface
        public void openImport() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    startActivityForResult(
                            new Intent(MainActivity.this, ImportActivity.class), REQ_JW);
                }
            });
        }

        /** 扫码结果确认后，才进设备页（用户主动点） */
        @android.webkit.JavascriptInterface
        public void openLifeWithPayload(String payload) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        Intent i = new Intent(MainActivity.this, cn.ntu.kebiao.life.LifeActivity.class);
                        if (payload != null && !payload.isEmpty()) i.putExtra("payload", payload);
                        startActivity(i);
                    } catch (Exception ignored) { }
                }
            });
        }

        @android.webkit.JavascriptInterface
        public void openScan() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        // 直接拉起扫码相机，不经过任何中间页面
                        startActivityForResult(new Intent(MainActivity.this,
                                cn.ntu.kebiao.life.ScannerActivity.class), REQ_SCAN);
                    } catch (Exception ignored) { }
                }
            });
        }

        /** 校园卡余额缓存（由校园服务容器抓取后写入） */
        @android.webkit.JavascriptInterface
        public String walletCached() {
            try {
                return cn.ntu.kebiao.life.WalletStore.read(MainActivity.this).toString();
            } catch (Throwable t) {
                return "{\"ok\":false}";
            }
        }

        /** 异步读取订单，避免 WebView JS 桥接线程等待网络。 */
        @android.webkit.JavascriptInterface
        public void laundryLeftAsync() {
            new Thread(() -> {
                String json = laundryLeft();
                final String js = "window.__KB_APP__ && window.__KB_APP__.onLaundryResult("
                    + org.json.JSONObject.quote(json) + ")";
                WebView current = web;
                if (current != null) current.post(() -> {
                    if (web == current && !isFinishing()) current.evaluateJavascript(js, null);
                });
            }, "laundry-refresh").start();
        }

        /** 洗衣剩余时间（走生活轻享的 order 接口） */
        @android.webkit.JavascriptInterface
        public String laundryLeft() {
            try {
                return cn.ntu.kebiao.life.LaundryApi.remaining(MainActivity.this).toString();
            } catch (Throwable t) {
                return "{\"ok\":false,\"error\":\"" + (t.getMessage() == null ? "ERR" : t.getMessage()) + "\"}";
            }
        }

        /** 2.0.75：校园生活（生活轻享）有没有登录态 —— 首页据此决定是进登录页还是直接进扫一扫 */
        @android.webkit.JavascriptInterface
        public boolean lifeLogged() {
            try {
                return !new cn.ntu.kebiao.life.SessionStore(MainActivity.this).token().isEmpty();
            } catch (Throwable t) { return false; }
        }

        @android.webkit.JavascriptInterface
        public void openLife() {
            openLife("");
        }

        /**
         * 打开校园生活原生页，并指定落在哪个 tab。
         * tab: "" 首页 / "orders" 订单（洗衣进度在这里）/ "account" 我的
         * 以前只能落首页，老板还得再点一次；带过去能省一次渲染 + 一次列表请求的往返。
         * 热启动时走 commitLife 的 REORDER_TO_FRONT，只按 tab 局部重建，不重新 create。
         */
        @android.webkit.JavascriptInterface
        public void openLife(final String tab) {
            if (lifeWarm) {
                commitLife(tab);
                return;
            }
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    commitLife(tab);
                }
            });
        }

        /** 校园卡是否已绑定 */
                /** 校园卡余额缓存：{"ok":true,"value":..,"at":..} */
                /** 打开校园卡（绑定 / 余额 / 付款码 / 扫一扫） */
                /** 直接进校园卡扫码付款（扫食堂/超市的收款码） */
                /** 校园卡支付仅交给官方页面，不把设备码误作付款码。 */
        @android.webkit.JavascriptInterface
        public void openCardPayment() {
            runOnUiThread(() -> {
                Intent i = new Intent(MainActivity.this, cn.ntu.kebiao.life.CampusWebActivity.class);
                i.putExtra(cn.ntu.kebiao.life.CampusWebActivity.EXTRA_TITLE, "校园卡支付");
                i.putExtra(cn.ntu.kebiao.life.CampusWebActivity.EXTRA_URL,
                    "https://pay.ntu.edu.cn/scard" + "recharge" + "5118" + "Z0" + "10");
                i.putExtra(cn.ntu.kebiao.life.CampusWebActivity.EXTRA_PAYMENT, true);
                startActivity(i);
            });
        }

        @android.webkit.JavascriptInterface
        public void openCampus(String url, String title) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        Intent i = new Intent(MainActivity.this, cn.ntu.kebiao.life.CampusWebActivity.class);
                        if (url != null && !url.isEmpty()) i.putExtra("url", url);
                        if (title != null && !title.isEmpty()) i.putExtra("title", title);
                        startActivity(i);
                    } catch (Exception ignored) { }
                }
            });
        }

        /** 缴费平台是否已登录（页面级 Cookie 判定） */
        @android.webkit.JavascriptInterface
        public boolean powerLoggedIn() {
            try { return cn.ntu.kebiao.life.PowerApi.loggedIn(); } catch (Throwable t) { return false; }
        }

        /** 拉楼栋或房间列表：kind = "building" | "room" */
        @android.webkit.JavascriptInterface
        public String powerLists(String kind, int school, int building) {
            try {
                org.json.JSONArray arr = "building".equals(kind)
                    ? cn.ntu.kebiao.life.PowerApi.buildings(school)
                    : cn.ntu.kebiao.life.PowerApi.rooms(school, building);
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("ok", true);
                o.put("list", arr);
                return o.toString();
            } catch (Throwable t) {
                return err(t);
            }
        }

        /** 异步取楼栋/房间：和电量一样不能在 JS 桥接线程上同步等校园网 */
        @android.webkit.JavascriptInterface
        public void powerListsAsync(String kind, int school, int building, int requestId) {
            new Thread(() -> {
                final String json = powerLists(kind, school, building);
                runOnUiThread(() -> {
                    try {
                        web.evaluateJavascript(
                            "window.__KB_APP__ && window.__KB_APP__.onPowerListsResult(" + requestId + ","
                                + org.json.JSONObject.quote(kind) + "," + building + ","
                                + org.json.JSONObject.quote(json) + ")", null);
                    } catch (Throwable ignored) { }
                });
            }, "power-lists").start();
        }
        /** 异步查电量：避免 WebView 的 JS 桥接线程在校园网慢请求中停住。 */
        @android.webkit.JavascriptInterface
        public void powerFetchAsync(int school, int building, int room, int requestId) {
            new Thread(() -> {
                String json = powerFetch(school, building, room);
                final String js = "window.__KB_APP__ && window.__KB_APP__.onPowerResult("
                    + requestId + "," + school + "," + building + "," + room + "," + org.json.JSONObject.quote(json) + ")";
                WebView current = web;
                if (current != null) current.post(() -> {
                    if (web == current && !isFinishing()) current.evaluateJavascript(js, null);
                });
            }, "power-fetch").start();
        }

        /** 查剩余电量 */
        @android.webkit.JavascriptInterface
        public String powerFetch(int school, int building, int room) {
            try {
                if (!cn.ntu.kebiao.life.PowerApi.loggedIn()) {
                    org.json.JSONObject need = new org.json.JSONObject();
                    need.put("ok", false);
                    need.put("error", "NO_LOGIN");
                    return need.toString();
                }
                double v = cn.ntu.kebiao.life.PowerApi.balance(school, building, room);
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("ok", true);
                o.put("balance", v);
                return o.toString();
            } catch (Throwable t) {
                return err(t);
            }
        }

        /** 登录缴费平台：开我们自己的壳，隐藏 WebView 走学校统一身份认证 */
        @android.webkit.JavascriptInterface
        public void powerLogin(String user, String pass, int requestId) {
            pendingPowerLoginId = requestId;
            lastPowerLoginId = requestId;
            cn.ntu.kebiao.life.PowerLoginActivity.dbg("桥收到 powerLogin id=" + requestId + " user=" + user);
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(MainActivity.this,
                            cn.ntu.kebiao.life.PowerLoginActivity.class);
                    if (user != null) i.putExtra(cn.ntu.kebiao.life.PowerLoginActivity.EXTRA_USER, user);
                    if (pass != null) i.putExtra(cn.ntu.kebiao.life.PowerLoginActivity.EXTRA_PASS, pass);
                    cn.ntu.kebiao.life.PowerLoginActivity.dbg("startActivityForResult 发出");
                    startActivityForResult(i, REQ_POWER_LOGIN);
                } catch (Throwable t) {
                    cn.ntu.kebiao.life.PowerLoginActivity.dbg("startActivity 失败 " + android.util.Log.getStackTraceString(t));
                    emitPowerLogin(false, "打不开登录页");
                }
            });
        }

        /** 充宿舍电费：金额和支付方式在我们自己的壳里选，底层还是缴费平台 */
        @android.webkit.JavascriptInterface
        public void powerRecharge(String label, String bName, String rName, String amount,
                                  String pay, int requestId) {
            pendingRechargeId = requestId;
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(MainActivity.this,
                            cn.ntu.kebiao.life.RechargeActivity.class);
                    i.putExtra(cn.ntu.kebiao.life.RechargeActivity.EXTRA_LABEL, label);
                    i.putExtra(cn.ntu.kebiao.life.RechargeActivity.EXTRA_BUILDING_NAME, bName);
                    i.putExtra(cn.ntu.kebiao.life.RechargeActivity.EXTRA_ROOM_NAME, rName);
                    i.putExtra(cn.ntu.kebiao.life.RechargeActivity.EXTRA_AMOUNT, amount);
                    i.putExtra(cn.ntu.kebiao.life.RechargeActivity.EXTRA_PAY, pay);
                    i.putExtra(cn.ntu.kebiao.life.RechargeActivity.EXTRA_USER,
                            cn.ntu.kebiao.life.SecureStore.user(MainActivity.this));
                    i.putExtra(cn.ntu.kebiao.life.RechargeActivity.EXTRA_PASS,
                            cn.ntu.kebiao.life.SecureStore.pass(MainActivity.this));
                    startActivityForResult(i, REQ_RECHARGE);
                } catch (Throwable t) {
                    emitRecharge(false, "打不开充值页");
                }
            });
        }

        /** 状态栏/导航栏跟随页面主题：bg = #RRGGBB，lightIcons = 图标用深色画 */
        @android.webkit.JavascriptInterface
        public void setTheme(final String bg, final boolean lightIcons) {
            runOnUiThread(() -> {
                try {
                    int c = Color.parseColor(bg);
                    Window w = getWindow();
                    w.setStatusBarColor(c);
                    w.setNavigationBarColor(c);
                    int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
                    if (lightIcons) {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        }
                    }
                    w.getDecorView().setSystemUiVisibility(flags);
                } catch (Throwable ignored) { }
            });
        }

        /** 兼容旧调用：true = 深色模式（图标改浅色） */
        @android.webkit.JavascriptInterface
        public void setStatusBarDark(boolean dark) {
            setTheme(dark ? "#0F1115" : "#FFFFFF", !dark);
        }

        /** 版本串给「我的」页显示，省得页面里再写死一个会过期的号 */
        @android.webkit.JavascriptInterface
        public String appVersion() {
            try {
                android.content.pm.PackageInfo pi = getPackageManager()
                        .getPackageInfo(getPackageName(), 0);
                return "医刻 " + pi.versionName + " (" + pi.versionCode + ")";
            } catch (Throwable t) {
                return "医刻";
            }
        }

        /**
         * 一键开启无障碍：调起系统无障碍设置并直接定位到本应用，再让用户点一次开关。
         *
         * 以前这里只发 ACTION_ACCESSIBILITY_SETTINGS，落在列表顶部，HarmonyOS 的无障碍
         * 列表有 200+ 条，用户得一路往下翻才能找到「医刻」，所以体验上等于「没反应」。
         * 现在按 ROM 尝试直连本应用详情页，失败才退回总列表。
         */
        @android.webkit.JavascriptInterface
        public void openA11ySettings() {
            runOnUiThread(() -> {
                String pkg = getPackageName();
                String svc = pkg + "/cn.ntu.kebiao.life.CardBalanceService";
                String[] extras = new String[] {
                    ":settings:fragment_args_key", "com.android.settings.SHOW_FRAGMENT"
                };
                // 1) 华为/荣耀：Settings$AccessibilitySettingsActivity 支持 key 定位
                if (tryA11yIntent(new android.content.ComponentName(
                        "com.android.settings",
                        "com.android.settings.accessibility.AccessibilitySettingsActivity"),
                        pkg + ":" + svc)) return;
                // 2) 原生设置标准组件
                if (tryA11yIntent(new android.content.ComponentName(
                        "com.android.settings",
                        "com.android.settings.Settings$AccessibilitySettingsActivity"),
                        pkg + ":" + svc)) return;
                // 3) 兜底：无障碍总列表
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    i.putExtra(":settings:fragment_args_key", pkg + ":" + svc);
                    i.putExtra(":settings:show_fragment_args", bundleFor(pkg + ":" + svc));
                    startActivity(i);
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "请到系统设置 → 无障碍 里开启「医刻」", Toast.LENGTH_LONG).show();
                }
            });
        }

        private boolean tryA11yIntent(android.content.ComponentName cn, String key) {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                i.setComponent(cn);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                i.putExtra(":settings:fragment_args_key", key);
                i.putExtra(":settings:show_fragment_args", bundleFor(key));
                startActivity(i);
                return true;
            } catch (Throwable t) {
                return false;
            }
        }

        private Bundle bundleFor(String key) {
            Bundle b = new Bundle();
            b.putString(":settings:fragment_args_key", key);
            b.putInt(":settings:fragment_args_is_highlight", 1);
            return b;
        }

        private String err(Throwable t) {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("ok", false);
                o.put("error", t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
                return o.toString();
            } catch (Exception e) { return "{\"ok\":false,\"error\":\"unknown\"}"; }
        }

        @android.webkit.JavascriptInterface
        public void openPickup() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        startActivity(new Intent(MainActivity.this,
                                cn.ntu.kebiao.life.PickupActivity.class));
                    } catch (Exception ignored) { }
                }
            });
        }

        /** 身份码预热：App 起来就把码取回来存好，进「快递」页不再等网络 */
        @android.webkit.JavascriptInterface
        public void prefetchIdentity() {
            try { cn.ntu.kebiao.life.Prefetch.identity(MainActivity.this); } catch (Throwable ignored) { }
        }

        /** 校园卡余额：无障碍服务读到的值（不联网、不 root） */
        @android.webkit.JavascriptInterface
        public String cardAuto() {
            try {
                android.content.SharedPreferences p =
                    getSharedPreferences(cn.ntu.kebiao.life.CardBalanceService.PREFS, MODE_PRIVATE);
                org.json.JSONObject o = new org.json.JSONObject();
                String v = p.getString(cn.ntu.kebiao.life.CardBalanceService.KEY_VALUE, "");
                o.put("ok", !v.isEmpty());
                o.put("value", v);
                o.put("at", p.getLong(cn.ntu.kebiao.life.CardBalanceService.KEY_AT, 0));
                o.put("enabled", cardServiceEnabled());
                o.put("seen", p.getLong(cn.ntu.kebiao.life.CardBalanceService.KEY_SEEN, 0));
                // 2.0.67：服务代码里其实早就按 label 分辨「哪一次读数是今日校园带来的」，
                // 这里把它带出去，首页才敢写「今日校园读数」而不是笼统的「读数」。
                o.put("src", cn.ntu.kebiao.life.CardBalanceService.sourceLabel(MainActivity.this));
                try {
                    String dbg = android.provider.Settings.Secure.getString(getContentResolver(),
                        android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                    o.put("dbg", dbg == null ? "null" : dbg);
                } catch (Throwable t2) { o.put("dbg", "ERR:" + t2.getClass().getSimpleName()); }
                return o.toString();
            } catch (Exception e) { return "{\"ok\":false,\"enabled\":false}"; }
        }

        /** 无障碍服务开没开：设置里写着 + 服务自己最近 10 分钟内活过，两个都算 */
        @android.webkit.JavascriptInterface
        public boolean cardServiceEnabled() {
            try {
                String on = android.provider.Settings.Secure.getString(getContentResolver(),
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                if (on != null) {
                    String me = getPackageName() + "/cn.ntu.kebiao.life.CardBalanceService";
                    String me2 = getPackageName() + "/.life.CardBalanceService";
                    String low = on.toLowerCase(java.util.Locale.ROOT);
                    if (low.contains(me.toLowerCase(java.util.Locale.ROOT))
                        || low.contains(me2.toLowerCase(java.util.Locale.ROOT))) return true;
                }
                // 覆盖安装后系统会把这条抹掉，但服务其实还在跑 → 用自证心跳兜住
                long seen = getSharedPreferences(cn.ntu.kebiao.life.CardBalanceService.PREFS, MODE_PRIVATE)
                    .getLong(cn.ntu.kebiao.life.CardBalanceService.KEY_SEEN, 0L);
                return seen > 0 && System.currentTimeMillis() - seen < 10 * 60 * 1000L;
            } catch (Exception e) { return false; }
        }

        /** 跳到系统「无障碍」设置，让用户开关 */
        @android.webkit.JavascriptInterface
        public void openCardSettings() {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception ignored) { }
            });
        }

        /** 打开今日校园（用户在里面看一次校园卡，余额就会被读到） */
        @android.webkit.JavascriptInterface
        public void openCpdaily() {
            runOnUiThread(() -> {
                try {
                    Intent i = launchIntentFor("com.wisedu.cpdaily");
                    if (i == null) {
                        android.widget.Toast.makeText(MainActivity.this, "找不到今日校园（未安装或不可见）", android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception ignored) { }
            });
        }

        /** 校园卡付款：写下一次性任务 + 打开今日校园，服务会自动点「扫一扫」 */
        @android.webkit.JavascriptInterface
        public void openCpdailyScan() {
            try {
                getSharedPreferences(cn.ntu.kebiao.life.CardBalanceService.PREFS, MODE_PRIVATE)
                    .edit()
                    .putInt(cn.ntu.kebiao.life.CardBalanceService.KEY_SCAN_TASK, 1)
                    .putLong(cn.ntu.kebiao.life.CardBalanceService.KEY_SCAN_DEADLINE,
                        System.currentTimeMillis() + 25000L)
                    .apply();
            } catch (Throwable ignored) { }
            openCpdaily();
        }

        /** 校园卡页面：写下任务 2 + 打开今日校园，服务会自动点进「校园卡服务」 */
        @android.webkit.JavascriptInterface
        public void openCpdailyCard() {
            if (!cardServiceEnabled()) {
                android.widget.Toast.makeText(MainActivity.this,
                    "\u65e0\u969c\u788d\u6ca1\u5f00\uff1a\u53ea\u80fd\u5230\u4eca\u65e5\u6821\u56ed\u9996\u9875\uff0c\u5f00\u4e86\u624d\u80fd\u76f4\u63a5\u843d\u5230\u6821\u56ed\u5361",
                    android.widget.Toast.LENGTH_LONG).show();
            }
            try {
                getSharedPreferences(cn.ntu.kebiao.life.CardBalanceService.PREFS, MODE_PRIVATE)
                    .edit()
                    .putInt(cn.ntu.kebiao.life.CardBalanceService.KEY_SCAN_TASK, 2)
                    .putLong(cn.ntu.kebiao.life.CardBalanceService.KEY_SCAN_DEADLINE,
                        System.currentTimeMillis() + 25000L)
                    .apply();
            } catch (Throwable ignored) { }
            openCpdaily();
        }

        @android.webkit.JavascriptInterface
        public String platform() {
            return "android";
        }
    }

    /** 把教务系统抓到的课程注入页面并导入 */
    private void applyImportedCourses(String json) {
        if (json == null || json.isEmpty()) return;
        String quoted;
        try {
            quoted = org.json.JSONObject.quote(json);
        } catch (Exception e) {
            return;
        }
        String js = "(function(){try{"
                + "if(!window.__KB_APP__){return 'no-app';}"
                + "var s=" + quoted + ";"
                + "if(!window.__KB_APP__.previewImport){return 'err:preview-not-ready';}"
                + "window.__KB_APP__.previewImport(JSON.parse(s),'replace');"
                + "var r={ok:true,preview:true};"
                + "return JSON.stringify(r);"
                + "}catch(e){return 'err:'+e.message;}})()";
        web.evaluateJavascript(js, new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                if (value == null || value.contains("err") || value.contains("no-app")) {
                    Toast.makeText(MainActivity.this,
                            "导入失败：" + value, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(MainActivity.this, "已读取，核对课程后点确认保存", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    /** 外链交给系统浏览器（教务系统、帮助文档等）；站内 file:// 自己处理。 */
    private boolean openExternally(Uri u) {
        if (u == null) return false;
        String scheme = u.getScheme() == null ? "" : u.getScheme();
        if ("file".equals(scheme) || "about".equals(scheme)
                || "data".equals(scheme) || "blob".equals(scheme)) {
            return false;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception ignored) { }
        return true;
    }

    /** 登录结果回页面（ok=false 时 err 是人话） */
    private void emitPowerLogin(final boolean ok, final String err) {
        final int id = pendingPowerLoginId;
        pendingPowerLoginId = 0;
        final String js = "window.__KB_APP__ && window.__KB_APP__.onPowerLoginResult(" + id + ","
                + ok + "," + quote(err) + ")";
        // 先把登录态推给页面：这样页面紧接着判断「要不要弹选宿舍」时，
        // 读的是内存里的值，不用再穿一次 JS 桥同步等 Cookie（一次桥往返 ≈ 一帧卡顿）
        final WebView current = web;
        if (ok && current != null) {
            current.post(() -> {
                if (web == current && !isFinishing()) {
                    try {
                        current.evaluateJavascript(
                            "window.__KB_APP__ && window.__KB_APP__.onPowerAlive && window.__KB_APP__.onPowerAlive()",
                            null);
                    } catch (Throwable ignored) { }
                }
            });
        }
        postJs(js);
    }

    /** 充值壳关闭后回页面：result 传「ok」/「cancel」/错误 */
    private void emitRecharge(boolean ok, String err) {
        final int id = pendingRechargeId;
        pendingRechargeId = 0;
        postJs("window.__KB_APP__ && window.__KB_APP__.onPowerRechargeResult(" + id + ","
                + ok + "," + quote(err) + ")");
    }

    private static String quote(String s) {
        try { return org.json.JSONObject.quote(s == null ? "" : s); } catch (Exception e) { return "\"\""; }
    }

    private void postJs(final String js) {
        final WebView current = web;
        if (current == null) return;
        current.post(() -> {
            if (web == current && !isFinishing()) {
                try { current.evaluateJavascript(js, null); } catch (Throwable ignored) { }
            }
        });
    }

    /** 拿一个能启动的 Intent：先试 getLaunchIntentForPackage，再枚举桌面入口 */
    private Intent launchIntentFor(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) return i;
            Intent probe = new Intent(Intent.ACTION_MAIN);
            probe.addCategory(Intent.CATEGORY_LAUNCHER);
            probe.setPackage(pkg);
            java.util.List<android.content.pm.ResolveInfo> list =
                getPackageManager().queryIntentActivities(probe, 0);
            if (list != null && !list.isEmpty()) {
                android.content.pm.ResolveInfo ri = list.get(0);
                Intent j = new Intent(Intent.ACTION_MAIN);
                j.addCategory(Intent.CATEGORY_LAUNCHER);
                j.setComponent(new android.content.ComponentName(
                    ri.activityInfo.packageName, ri.activityInfo.name));
                return j;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_SCAN) {
            // 扫到码不跳页面：把内容交回网页，由网页原地弹一条结果
            if (resultCode == RESULT_OK && data != null) {
                String payload = data.getStringExtra("payload");
                if (payload != null && !payload.isEmpty() && web != null) {
                    final String js = "window.__KB_APP__ && window.__KB_APP__.onScan("
                        + org.json.JSONObject.quote(payload) + ")";
                    web.post(new Runnable() {
                        @Override public void run() {
                            try { web.evaluateJavascript(js, null); } catch (Throwable ignored) { }
                        }
                    });
                }
            }
            return;
        }
        if (requestCode == REQ_FILE) {
            if (filePathCallback != null) {
                Uri[] result = null;
                if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                    result = new Uri[]{ data.getData() };
                }
                filePathCallback.onReceiveValue(result);
                filePathCallback = null;
            }
            return;
        }
        if (requestCode == REQ_JW) {
            if (resultCode == RESULT_OK && data != null) {
                applyImportedCourses(data.getStringExtra(ImportActivity.EXTRA_JSON));
            }
            return;
        }
        if (requestCode == REQ_POWER_LOGIN) {
            // 正常路径：登录壳 finish() 后回到这里。先清掉 2.0.56 的兜底标记，
            // 否则紧接着的 onResume 会把同一次登录再补一遍（页面收到重复回调）
            try {
                getSharedPreferences("power", MODE_PRIVATE).edit().putInt("pendingOk", 0).apply();
            } catch (Throwable ignored) { }
            boolean ok = resultCode == RESULT_OK;
            emitPowerLogin(ok, ok ? "" : "已取消登录");
            return;
        }
        if (requestCode == REQ_RECHARGE) {
            boolean ok = resultCode == RESULT_OK;
            emitRecharge(ok, ok ? "" : "已取消充值");
            if (ok) postJs("window.__KB_APP__ && window.__KB_APP__.refreshPower(true)");
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 自己退到后台 = 生活页跟着走；下次点进来是冷启动，才能干净地直接落到指定 tab
        if (isFinishing()) lifeWarm = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 补回丢失的登录结果：PowerLoginActivity 成功后会写 pendingOk，
        // 正常情况下 onActivityResult 已经把它消费掉，这里就走空；只有在
        // MainActivity 被系统重建、onActivityResult 丢失时才会真的触发（2.0.56）
        drainPowerPending();
        // 从「校园服务」容器返回时，让首页重新读一次余额/洗衣缓存
        if (web != null) {
            web.post(new Runnable() {
                @Override public void run() {
                    try {
                        web.evaluateJavascript(
                            "window.__KB_APP__ && window.__KB_APP__.refreshAssets && window.__KB_APP__.refreshAssets()", null);
                    } catch (Throwable ignored) { }
                }
            });
        }
    }

    /**
     * 登录壳留下的「待回传结果」。
     * finish() 前写，本方法读完立即清，30 秒内的才认，防止陈年标记误触发。
     */
    private void drainPowerPending() {
        try {
            android.content.SharedPreferences sp = getSharedPreferences("power", MODE_PRIVATE);
            int ok = sp.getInt("pendingOk", 0);
            long at = sp.getLong("pendingAt", 0L);
            if (ok == 0) return;
            sp.edit().putInt("pendingOk", 0).apply();
            if (System.currentTimeMillis() - at > 30000L) {
                cn.ntu.kebiao.life.PowerLoginActivity.dbg("pending 过期，丢弃 age="
                        + (System.currentTimeMillis() - at));
                return;
            }
            cn.ntu.kebiao.life.PowerLoginActivity.dbg("onResume 补回丢失的登录结果 user=" + sp.getString("pendingUser", ""));
            if (pendingPowerLoginId == 0) pendingPowerLoginId = lastPowerLoginId;
            emitPowerLogin(true, "");
        } catch (Throwable ignored) { }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
    }

    @Override
    public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        // 先让页面处理：关抽屉 → 回课表 Tab；只有页面说 exit 才真正退出
        web.evaluateJavascript("(function(){try{return window.__KB_APP__&&window.__KB_APP__.handleBack?window.__KB_APP__.handleBack():'exit';}catch(e){return 'exit';}})()",
            new ValueCallback<String>() {
                @Override public void onReceiveValue(String v) {
                    if (v != null && v.contains("exit")) exitApp();
                }
            });
    }

    /** 真正退出（页面返回 exit 且无历史可退时用） */
    private void exitApp() {
        if (web != null && web.canGoBack()) { web.goBack(); return; }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
