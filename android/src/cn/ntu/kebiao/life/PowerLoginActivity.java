package cn.ntu.kebiao.life;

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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 缴费平台登录（自己的壳，看不到学校页面）。
 *
 * 底层仍然是学校的统一身份认证：一个 1×1 的隐藏 WebView 打开
 * pay.ntu.edu.cn/signAuthentication?url=openUserPayProList，跳转到
 * authserver.ntu.edu.cn 后由我们注入脚本填学号密码并点「登录」，
 * 页面自己的 JS 完成密码加密，登录成功回到 pay 域就取 Cookie 收工。
 *
 * 这样不用自己复刻 CAS 的 AES 加密，也不会把密码交给任何第三方。
 * 只有在需要输验证码时才把网页露出来（authserver 连续失败会出验证码）。
 */
public class PowerLoginActivity extends Activity {
    public static final String EXTRA_USER = "user";
    public static final String EXTRA_PASS = "pass";

    private static final String SSO = "https://pay.ntu.edu.cn/signAuthentication?url=openUserPayProList";
    private static final String AUTH_HOST = "authserver.ntu.edu.cn";
    private static final String PAY_HOST = "pay.ntu.edu.cn";
    private static final long TIMEOUT_MS = 60000L;

    private EditText etUser;
    private EditText etPass;
    private CheckBox cbRemember;
    private TextView tvStatus;
    private WebView web;
    private Button btnGo;

    private boolean running;
    private boolean revealed;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> {
        if (!running) return;
        running = false;
        setBusy(false);
        say("登录超时：学校认证页没回来。检查网络后重试。");
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        appCtx = this;
        dbg("onCreate 开始");
        try {
            buildUi();
            dbg("UI 建好");
            String u = getIntent().getStringExtra(EXTRA_USER);
            String p = getIntent().getStringExtra(EXTRA_PASS);
            if (u == null || u.isEmpty()) u = SecureStore.user(this);
            if (p == null || p.isEmpty()) p = SecureStore.pass(this);
            dbg("SecureStore 读完 user=" + (u == null ? "null" : u));
            if (u != null) etUser.setText(u);
            if (p != null) etPass.setText(p);
            cbRemember.setChecked(!(p == null || p.isEmpty()));
            dbg("WebView 备好");
            if (u != null && !u.isEmpty() && p != null && !p.isEmpty()) start();
            dbg("onCreate 结束");
        } catch (Throwable t) {
            dbg("崩溃 " + android.util.Log.getStackTraceString(t));
            say("启动失败：" + t);
        }
    }

    /** 调试落盘：/sdcard/Android/data/cn.ntu.kebiao/files/dbg/power.log */
    public static android.content.Context appCtx;

    public static void dbg(String msg) {
        try {
            android.content.Context c = appCtx;
            java.io.File dir = c != null
                    ? new java.io.File(c.getExternalFilesDir(null), "dbg")
                    : new java.io.File(android.os.Environment.getExternalStorageDirectory(),
                            "Android/data/cn.ntu.kebiao/files/dbg");
            if (!dir.exists()) dir.mkdirs();
            java.io.File f = new java.io.File(dir, "power.log");
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                    .format(new java.util.Date()) + " " + msg + "\n");
            w.close();
        } catch (Throwable ignored) { }
    }

    /** 无障碍服务是否已启用。2.0.73 起不再申请 WRITE_SECURE_SETTINGS（签名级权限，商店必驳），
     *  只做只读检测；没开就引导用户去系统设置里手动开。 */
    public static boolean accessibilityOn(android.content.Context c) {
        try {
            String me = c.getPackageName() + "/" + cn.ntu.kebiao.life.CardBalanceService.class.getName();
            String on = android.provider.Settings.Secure.getString(c.getContentResolver(),
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return on != null && on.toLowerCase(java.util.Locale.ROOT)
                    .contains(me.toLowerCase(java.util.Locale.ROOT));
        } catch (Throwable t) {
            dbg("无障碍 读取状态失败 " + t);
            return false;
        }
    }

    /** 打开系统「无障碍」设置页，让用户自己把开关拨开 */
    public static void openAccessibilitySettings(android.app.Activity a) {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (Throwable t) {
            dbg("无障碍 打开设置页失败 " + t);
        }
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private void buildUi() {
        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, dp(12));
        root.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("登录缴费平台");
        title.setTextSize(19);
        title.setTextColor(Color.rgb(17, 24, 39));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("用统一身份认证的学号和密码。密码只加密保存在这台手机里，卸载即清除。");
        sub.setTextSize(12.5f);
        sub.setTextColor(Color.rgb(107, 114, 128));
        sub.setPadding(0, dp(6), 0, dp(14));
        root.addView(sub);

        etUser = field("学号", false);
        root.addView(etUser);
        etPass = field("密码", true);
        root.addView(etPass);

        cbRemember = new CheckBox(this);
        cbRemember.setText("记住密码，下次直接查");
        cbRemember.setTextSize(13);
        cbRemember.setTextColor(Color.rgb(55, 65, 81));
        cbRemember.setChecked(true);
        cbRemember.setPadding(0, dp(8), 0, dp(8));
        root.addView(cbRemember);

        tvStatus = new TextView(this);
        tvStatus.setTextSize(12.5f);
        tvStatus.setTextColor(Color.rgb(190, 18, 60));
        tvStatus.setPadding(0, dp(4), 0, dp(10));
        root.addView(tvStatus);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);

        Button cancel = new Button(this);
        cancel.setText("取消");
        cancel.setAllCaps(false);
        cancel.setOnClickListener(v -> finish());
        foot.addView(cancel);

        btnGo = new Button(this);
        btnGo.setText("登录");
        btnGo.setAllCaps(false);
        btnGo.setOnClickListener(v -> start());
        foot.addView(btnGo);
        root.addView(foot);

        // 网页铺满整屏放在最底层，几乎全透明；上面盖着我们自己的不透明界面。
        // 页面按真实屏幕宽度排版，注入、点击、滑块拖动才有效；用户看到的是自家 UI。
        prepareWeb();
        root.setBackgroundColor(0xFFFFFFFF);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(0xFFFFFFFF);
        frame.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);
    }

    private EditText field(String hint, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setInputType(secret
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        e.setLayoutParams(lp);
        return e;
    }

    private void prepareWeb() {
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString("Mozilla/5.0 (Linux; Android 14; NTU) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        WebView.setWebContentsDebuggingEnabled(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setBackgroundColor(Color.WHITE);
        web.setVisibility(View.VISIBLE);
        web.setAlpha(0.01f);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return inspect(url, false);
            }

            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap fav) {
                inspect(url, false);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                inspect(url, true);
            }
        });
    }

    /** 判断当前停在哪个页面：认证页要注入，pay 域非 SSO 页就是成功 */
    private boolean inspect(String url, boolean finished) {
        if (url == null) return false;
        dbg("inspect " + finished + " " + url);
        String host;
        try { host = new java.net.URI(url).getHost(); } catch (Exception e) { host = ""; }
        if (host == null) host = "";

        if (PAY_HOST.equalsIgnoreCase(host) && !url.contains("signAuthentication")) {
            dbg("命中 pay 成功页 " + url);
            done(true, "");
            return true;
        }
        if (AUTH_HOST.equalsIgnoreCase(host) && finished && running) {
            if (!filled) {
                filled = true;
                dbg("到认证页，准备填表 " + url);
                fillAuth(url);
            } else {
                dbg("认证页又回来了（可能密码错/验证码失败）" + url);
                tipOrRetry();
            }
        }
        return false;
    }

    private boolean filled;

    /** 滑块验证码：插件把正确答案存在实例的 x 上，直接照着拖 */
    private static final String SLIDER_JS = "(function(){"
            + "var box=document.querySelector('#captcha-id');"
            + "if(!box||getComputedStyle(box).display==='none'){return 'no-captcha';}"
            + "var jq=window.jQuery;var inst=jq&&jq('#sliderDiv').data('lgb.SliderCaptcha');"
            + "if(!inst||!inst.x){return 'no-inst';}"
            + "var target=inst.x;"
            + "var slider=document.querySelector('#sliderDiv .slider');"
            + "if(!slider){return 'no-handle';}"
            + "var r=slider.getBoundingClientRect();"
            + "var sx=r.left+r.width/2,sy=r.top+r.height/2;"
            + "function fire(el,type,x,y){el.dispatchEvent(new MouseEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y,view:window}));}"
            + "fire(slider,'mousedown',sx,sy);"
            + "var steps=24,k=0;"
            + "var timer=setInterval(function(){"
            + "k++;"
            + "fire(document,'mousemove',sx+target*k/steps,sy+(k%3));"
            + "if(k>=steps){clearInterval(timer);setTimeout(function(){fire(document,'mouseup',sx+target,sy);},40);}"
            + "},25);"
            + "return 'drag '+target;"
            + "})()";

    private void solveSlider() {
        if (!running || web == null) return;
        web.evaluateJavascript(SLIDER_JS, r -> dbg("滑块 " + r));
    }

    /** 认证页回到自己身上：把学校的报错读出来，别死循环 */
    private void tipOrRetry() {
        web.evaluateJavascript("(function(){"
                + "var e=document.querySelector('#msg,#showErrorTip,.auth_error,.error');"
                + "var t=e?e.innerText:'';"
                + "var b=document.querySelector('#captcha-id');"
                + "return JSON.stringify({tip:t,sld:!!b&&getComputedStyle(b).display!=='none'});"
                + "})()", r -> {
            dbg("回页状态 " + r);
            if (!running || r == null) return;
            if (r.contains("\"sld\":true")) { solveSlider(); return; }
            String tip = "";
            int i = r.indexOf("\"tip\":\"");
            if (i >= 0) {
                int j = r.indexOf('"', i + 7);
                if (j > i) tip = r.substring(i + 7, j);
            }
            done(false, tip.isEmpty() ? "登录没通过：学校认证页没放行，检查学号密码" : tip);
        });
    }

    /** 把认证页长什么样记下来（只看一次） */
    private void probe(String url) {
        if (probed) return;
        probed = true;
        web.evaluateJavascript("(function(){"
                + "try{"
                + "var ids=[].map.call(document.querySelectorAll('input'),function(e){return (e.id||e.name||'?')+':'+(e.type||'');});"
                + "var bs=[].map.call(document.querySelectorAll('button,input[type=submit],a.btn,.auth_login_btn'),function(e){return (e.id||e.className||e.tagName);});"
                + "return JSON.stringify({url:location.href,ids:ids,btns:bs,title:document.title,"
                + "form:(document.forms[0]?document.forms[0].outerHTML.slice(0,600):'')});"
                + "}catch(e){return 'probe-fail:'+e;}})()", r -> dbg("DOM " + r));
    }

    private boolean probed;

    /** 在认证页填表并提交；出现验证码就把网页露出来让人输 */
    private void fillAuth(String url) {
        probe(url);
        web.evaluateJavascript("(function(){"
                + "var t=document.body?document.body.innerText:'';"
                + "if(/\\u9a8c\\u8bc1\\u7801|captcha/i.test(t)&&!document.querySelector('#captchaImg')){return 'captcha';}"
                + "var u=document.querySelector('#username'),p=document.querySelector('#password');"
                + "if(!u||!p){return 'noform';}"
                + "u.value=" + quote(etUser.getText().toString().trim()) + ";"
                + "p.value=" + quote(etPass.getText().toString()) + ";"
                + "['input','change','blur'].forEach(function(k){u.dispatchEvent(new Event(k,{bubbles:true}));"
                + "p.dispatchEvent(new Event(k,{bubbles:true}));});"
                + "var b=document.querySelector('#login_submit')||document.querySelector('.auth_login_btn')"
                + "||document.querySelector('button[type=submit]')||document.querySelector('input[type=submit]');"
                + "if(b){b.click();return 'clicked';}"
                + "var f=document.querySelector('form');if(f){f.submit();return 'submit';}"
                + "return 'nobtn';"
                + "})()", result -> {
            dbg("注入结果 " + result);
            if (!running) return;
            if (result == null) return;
            String r = result == null ? "" : result.replace("\"", "");
            if ("captcha".equals(r)) {
                reveal("学校要求输入验证码，请在下面输完再点「登录」");
            } else if ("noform".equals(r) || "nobtn".equals(r)) {
                // 可能是错误提示页
                web.evaluateJavascript("(function(){var e=document.querySelector('#msg,#showErrorTip,.auth_error');"
                        + "return e?e.innerText:'';})()", tip -> {
                    if (tip != null && tip.length() > 2 && !"null".equals(tip)) {
                        done(false, tip.replace("\"", ""));
                    }
                });
            } else {
                // 点了登录：等页面把滑块验证码弹出来，再照着答案拖过去
                ui.postDelayed(this::solveSlider, 1400);
            }
        });
    }

    private static String quote(String s) {
        try { return JSONObject.quote(s == null ? "" : s); } catch (Exception e) { return "\"\""; }
    }

    private void reveal(String msg) {
        revealed = true;
        if (msg != null) say(msg);
    }

    private void say(String msg) {
        if (tvStatus != null) tvStatus.setText(msg == null ? "" : msg);
    }

    private void setBusy(boolean busy) {
        if (btnGo != null) {
            btnGo.setEnabled(!busy);
            btnGo.setText(busy ? "登录中…" : "登录");
        }
    }

    /** 开始一轮登录：清掉旧会话，重新走 SSO */
    private void start() {
        final String u = etUser.getText().toString().trim();
        final String p = etPass.getText().toString();
        if (u.isEmpty() || p.isEmpty()) { say("学号和密码都要填"); return; }
        if (running) return;
        running = true;
        revealed = false;
        filled = false;
        setBusy(true);
        say("正在登录…");
        ui.removeCallbacks(timeout);
        ui.postDelayed(timeout, TIMEOUT_MS);
        try {
            // 2.1.37：只清缴费平台自己的 Cookie。
            // 以前是 removeAllCookies(null)，把教务的 CASTGC 一起清掉 —— 于是「登一次缴费平台」
            // 等于「把教务也踢下线」，两个系统互相拆台。
            PowerApi.clearCookie();
        } catch (Throwable ignored) { }
        web.loadUrl(SSO);
    }

    /** 登录成功/失败统一出口：先验一次楼栋接口，防止「假成功」 */
    private void done(final boolean ok, final String err) {
        if (!running) return;
        running = false;
        ui.removeCallbacks(timeout);
        if (!ok) {
            setBusy(false);
            say("登录失败：" + (err == null || err.isEmpty() ? "学号或密码不对" : err));
            return;
        }
        say("正在确认登录状态…");
        new Thread(() -> {
            boolean good = false;
            String why = "";
            try {
                if (!PowerApi.loggedIn()) { why = "没有拿到登录态"; }
                else {
                    PowerApi.buildings(PowerApi.DEFAULT_SCHOOL);
                    good = true;
                }
            } catch (Throwable t) {
                why = t.getMessage() == null ? "接口不通" : t.getMessage();
                if ("NO_LOGIN".equals(why)) why = "登录没生效，再试一次";
            }
            final boolean g = good;
            final String w = why;
            ui.post(() -> {
                setBusy(false);
                if (!g) { say("登录没成功：" + w); return; }
                String user = etUser.getText().toString().trim();
                SecureStore.save(this, user, cbRemember.isChecked() ? etPass.getText().toString() : "");
                // 2.1.37：把会话落盘，划掉进程也不用重新登录
                PowerApi.saveCookie(getApplicationContext());
                // 落一份「待回传结果」：MainActivity 万一在回来的路上被系统重建，
                // onActivityResult 会丢，由它的 onResume 读这个标记把结果补回来（2.0.56）
                try {
                    getSharedPreferences("power", MODE_PRIVATE).edit()
                        .putInt("pendingOk", 1)
                        .putString("pendingUser", user)
                        .putLong("pendingAt", System.currentTimeMillis())
                        .apply();
                } catch (Throwable ignored) { }
                setResult(RESULT_OK, new Intent().putExtra("user", user));
                finish();
            });
        }, "power-login-verify").start();
    }

    @Override
    public void onBackPressed() {
        if (running) { running = false; ui.removeCallbacks(timeout); setBusy(false); }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(timeout);
        try { if (web != null) { web.stopLoading(); web.destroy(); } } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
