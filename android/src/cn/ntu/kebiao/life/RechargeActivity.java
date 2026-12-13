package cn.ntu.kebiao.life;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 充宿舍电费：选完金额直接到付款。
 *
 * 走学校缴费平台的移动版（MNetWorkUI），这条链实测能全自动：
 *   showPublic → 学生宿舍电费 → 登录页 → 统一身份认证（自动填表 + 自动过滑块）
 *   → 电费页（校区/楼栋/房间/金额）→ 下单 → 支付方式页 → 拉起微信/支付宝
 *
 * 速度优化（都在这一个文件里）：
 *   · 只认「页面里的函数就绪」再动手，不等固定延时；每一步 150ms 轮询，就绪立刻推进
 *   · 页面还没加载完就开始轮询，首屏一出来就点，不干等 onPageFinished
 *   · 登录态有效时 slogin 不会出现，直接跳到电费页
 * 每一步写一行日志到 /sdcard/Android/data/cn.ntu.kebiao/files/dbg/power.log。
 */
public class RechargeActivity extends Activity {
    public static final String EXTRA_LABEL = "label";
    public static final String EXTRA_BUILDING_NAME = "building_name";
    public static final String EXTRA_ROOM_NAME = "room_name";
    public static final String EXTRA_AMOUNT = "amount";
    public static final String EXTRA_PAY = "pay";
    public static final String EXTRA_USER = "user";
    public static final String EXTRA_PASS = "pass";

    private static final String HOME = "https://pay.ntu.edu.cn/MNetWorkUI/showPublic";
    private static final String AUTH_HOST = "authserver.ntu.edu.cn";
    private static final String PAY_HOST = "pay.ntu.edu.cn";
    private static final long TICK = 150;

    private FrameLayout box;
    private WebView web;
    private TextView status;
    private String amount = "20";
    /** "微信" | "支付宝" */
    private String pay = "微信";
    private String user = "";
    private String pass = "";
    private String bName = "";
    private String rName = "";

    private boolean running;
    private boolean authFilled;
    private boolean slideTried;
    /** probe 重入锁：非 null 表示上一拍的注入脚本还没回来，这一拍直接跳过 */
    private String pending;
    /** 0 待进电费页 · 1 待登录 · 2 待填表 · 3 待选支付 · 4 完成 */
    private int step;
    /** 下单只允许成功一次：tick 150ms 一拍，不锁就会连点生成一堆待支付订单 */
    private boolean ordered;
    private boolean paidChosen;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        PowerLoginActivity.appCtx = this;
        Intent i = getIntent();
        bName = nz(i.getStringExtra(EXTRA_BUILDING_NAME));
        rName = nz(i.getStringExtra(EXTRA_ROOM_NAME));
        amount = nz(i.getStringExtra(EXTRA_AMOUNT));
        if (amount.isEmpty()) amount = "20";
        pay = nz(i.getStringExtra(EXTRA_PAY));
        if (pay.isEmpty()) pay = "微信";
        user = nz(i.getStringExtra(EXTRA_USER));
        if (user.isEmpty()) user = nz(SecureStore.user(this));
        pass = nz(i.getStringExtra(EXTRA_PASS));
        if (pass.isEmpty()) pass = nz(SecureStore.pass(this));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        status = new TextView(this);
        status.setTextSize(12.5f);
        status.setTextColor(Color.rgb(55, 65, 81));
        status.setPadding(dp(16), dp(14), dp(16), dp(8));
        status.setText("正在打开缴费平台…");
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        box = new FrameLayout(this);
        root.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        PowerLoginActivity.dbg("充值 " + bName + " " + rName + " " + amount + " " + pay
                + " user=" + (user.isEmpty() ? "无" : user));
        prepareWeb();
        running = true;
        web.loadUrl(HOME);
        ui.postDelayed(tick, 200);
    }

    private static String nz(String s) { return s == null ? "" : s; }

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
        box.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return handleUrl(req.getUrl() == null ? "" : req.getUrl().toString());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return handleUrl(url);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                // 页面一落地就立刻催一轮，不等 150ms 定时器
                ui.postDelayed(tick, 30);
            }
        });
    }

    /** 微信 / 支付宝的 scheme 交给系统 App；https 的收银台页面留在 WebView 里自己跑完 */
    private boolean handleUrl(String url) {
        if (url == null) return false;
        boolean native_ = url.startsWith("weixin://") || url.startsWith("alipays://")
                || url.startsWith("alipayqr://") || url.startsWith("intent://");
        if (!native_) return false;   // wx.tenpay.com / mclient.alipay.com 是 https，必须让 WebView 自己加载
        PowerLoginActivity.dbg("跳支付 " + url.substring(0, Math.min(90, url.length())));
        if (url.startsWith("intent://")) {
            Intent i;
            try {
                i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            } catch (Throwable t) {
                PowerLoginActivity.dbg("parseUri 失败 " + t);
                return true;
            }
            String fallback = i.getStringExtra("browser_fallback_url");
            if (fallback != null && fallback.startsWith("https://")) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fallback)));
                    done("已打开支付宝收银台，付款后回来就行");
                    return true;
                } catch (Throwable ignored) { }
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(i);
                done("已交给支付宝，付款后回来就行");
            } catch (ActivityNotFoundException e) {
                status.setText("没装支付宝");
            } catch (Throwable t) {
                PowerLoginActivity.dbg("跳 intent 失败 " + t);
                status.setText("打不开支付 App");
            }
            return true;
        }
        try {
            Intent i2 = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i2);
            done("已交给支付 App，付款后回来就行");
        } catch (ActivityNotFoundException e) {
            status.setText("没装对应的支付 App");
        } catch (Throwable t) {
            PowerLoginActivity.dbg("跳支付失败 " + t);
        }
        return true;
    }

    private void done(String msg) {
        status.setText(msg);
        setResult(RESULT_OK, new Intent());
        running = false;
    }

    /**
     * 心跳：每 150ms 看一眼当前页面属于哪一步、该点的东西在不在。
     * 就绪就立刻推进一步，没就绪就下一拍再看 —— 比固定 sleep 快，也比固定 sleep 稳。
     */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running || web == null) return;
            String url = web.getUrl();
            if (url != null) step(url);
            ui.postDelayed(this, TICK);
        }
    };

    private void step(String url) {
        String host;
        try { host = new java.net.URI(url).getHost(); } catch (Exception e) { host = ""; }
        if (host == null) host = "";

        if (AUTH_HOST.equalsIgnoreCase(host)) {
            if (url.contains("reAuthCheck")) {
                status.setText("学校要求短信二次验证，请手动完成");
                return;
            }
            if (!authFilled) {
                authFilled = true;
                status.setText("正在自动登录…");
                PowerLoginActivity.dbg("充值页 " + url);
                fillAuth();
            }
            return;
        }
        if (!PAY_HOST.equalsIgnoreCase(host)) return;

        if (step == 0 && url.contains("/MNetWorkUI/showPublic")) {
            probe(OPEN_ELEC, r -> {
                if (!r.contains("ok")) return false;
                PowerLoginActivity.dbg("充值 进电费页 ok");
                step = 1;
                status.setText("正在进入学生宿舍电费…");
                return true;
            });
            return;
        }
        if (step <= 1 && url.contains("slogin.html")) {
            probe(CAS_LOGIN, r -> {
                if (!r.contains("ok")) return false;
                PowerLoginActivity.dbg("充值 点统一身份认证 ok");
                step = 2;
                status.setText("正在登录缴费平台…");
                return true;
            });
            return;
        }
        if (step <= 2 && url.contains("elecdetails")) {
            if (ordered) return;
            probe(prefillJs(bName, rName, amount), r -> {
                if (!r.contains("ok")) return false;
                ordered = true;
                PowerLoginActivity.dbg("充值 填表下单 ok");
                step = 3;
                status.setText("正在下单…");
                return true;
            });
            return;
        }
        if (step <= 3 && url.contains("paysuccess")) {
            if (paidChosen) return;
            probe(choosePay(), r -> {
                if (!r.contains("ok")) return false;
                paidChosen = true;
                PowerLoginActivity.dbg("充值 选支付并确认 ok");
                step = 4;
                status.setText("正在拉起支付…");
                return true;
            });
            return;
        }
        if (step >= 4 && url.contains("/MNetWorkUI/") && url.endsWith("showPublic")) {
            done("已回到缴费平台，付款完成后电量会自动刷新");
        }
    }

    /**
     * 轮询一段 JS，返回 "ok..." 就执行 done 回调并停。
     * ★ 必须防重入：tick 每 150ms 一拍，evaluateJavascript 是异步的，
     *   上一拍的点单脚本还没回来，下一拍又发一次 → 实测在电费页连点 20 次「下一步」，
     *   一次性生成 20 张待支付订单。pending 只有回调落地才清空。
     */
    private void probe(String code, java.util.function.Predicate<String> done) {
        if (web == null || pending != null) return;
        pending = "busy";
        web.evaluateJavascript(code, res -> {
            String r = res == null ? "" : res.replace("\"", "");
            if (r.startsWith("ok")) {
                if (done.test(r)) PowerLoginActivity.dbg("probe " + r);
            } else if (r.startsWith("err")) {
                PowerLoginActivity.dbg("probe " + r);
            }
            pending = null;
        });
    }

    /** 认证页：填学号密码点登录，再照着滑块答案拖 */
    private void fillAuth() {
        jsCb("(function(){"
                + "var u=document.querySelector('#username'),p=document.querySelector('#password');"
                + "if(!u||!p){return 'err noform';}"
                + "u.value=" + q(user) + ";p.value=" + q(pass) + ";"
                + "['input','change','blur'].forEach(function(k){u.dispatchEvent(new Event(k,{bubbles:true}));"
                + "p.dispatchEvent(new Event(k,{bubbles:true}));});"
                + "var b=document.querySelector('#login_submit');if(b){b.click();return 'ok clicked';}"
                + "var f=document.querySelector('form');if(f){f.submit();return 'ok submit';}"
                + "return 'err nobtn';})()", "登录注入", r -> {
            // 表单还没渲染出来就再来一次，最多 8 次（约 2.4 秒）
            if (r.startsWith("err noform") && authTries++ < 8) {
                ui.postDelayed(this::fillAuth, 300);
                return;
            }
            ui.postDelayed(this::solveSlider, 1200);
        });
    }

    private int authTries;
    private int slideTries;

    /**
     * 滑块：插件把缺口坐标存在实例 x 上。
     * ★ 原来只试一次（slideTried=true 就再也不进），实测认证页慢一拍渲染时
     *   第一次必然拿到 'err no-captcha'，然后整条链路卡死。改成最多重试 15 次。
     */
    private void solveSlider() {
        if (!running || web == null) return;
        jsCb(SLIDER, "滑块", r -> {
            if (r.startsWith("ok")) {
                PowerLoginActivity.dbg("充值 滑块通过 " + r);
                return;
            }
            if (slideTries++ < 15) {
                ui.postDelayed(this::solveSlider, 700);
            } else {
                PowerLoginActivity.dbg("充值 滑块放弃 " + r);
            }
        });
    }

    /** 带回调的注入：回调里拿到 JS 的返回值（已去引号） */
    private void jsCb(String code, String tag, java.util.function.Consumer<String> cb) {
        if (web == null) { cb.accept("err noweb"); return; }
        web.evaluateJavascript(code, res -> {
            String r = res == null ? "" : res.replace("\"", "");
            PowerLoginActivity.dbg("充值 " + tag + " → " + r);
            cb.accept(r);
        });
    }

    private void js(String code, String tag) {
        if (web == null) return;
        web.evaluateJavascript(code, r -> PowerLoginActivity.dbg("充值 " + tag + " → " + r));
    }

    // ───────────────────────── 页面脚本 ─────────────────────────

    private static final String OPEN_ELEC =
            "(function(){var el=[].slice.call(document.querySelectorAll('a')).filter(function(a){"
            + "return /\\u5b66\\u751f\\u5bbf\\u820d\\u7535\\u8d39/.test(a.innerText)&&/openPayProjectDeatil/.test(a.getAttribute('onclick')||'');})[0];"
            + "if(!el){return 'wait';}el.click();return 'ok clicked';})()";

    private static final String CAS_LOGIN =
            "(function(){var b=[].slice.call(document.querySelectorAll('input[type=button],button,a'))"
            + ".filter(function(x){return /\\u7edf\\u4e00\\u8eab\\u4efd\\u8ba4\\u8bc1/.test(x.value||x.innerText||'');})[0];"
            + "if(!b){return 'wait';}b.click();return 'ok clicked';})()";

    /** 支付方式页：按用户选的 01=支付宝 / 03=微信 勾选，再点确认支付 */
    private String choosePay() {
        String code = "支付宝".equals(pay) ? "01" : "03";
        return "(function(){"
                + "var rs=[].slice.call(document.querySelectorAll('input[name=payType]'));"
                + "if(!rs.length){return 'wait';}"
                + "var w=rs.filter(function(x){return x.value===" + q(code) + ";})[0]||rs[0];"
                + "if(!w.checked){w.click();}"
                + "var b=[].slice.call(document.querySelectorAll('button,input[type=button],a'))"
                + ".filter(function(x){return /\\u786e\\u8ba4\\u652f\\u4ed8/.test(x.innerText||x.value||'');})[0];"
                + "if(!b){return 'wait';}b.click();return 'ok paid '+w.value;})()";
    }

    /** 滑块：插件把缺口坐标存在实例 x 上 */
    private static final String SLIDER =
            "(function(){"
            + "var box=document.querySelector('#captcha-id');"
            + "if(!box||getComputedStyle(box).display==='none'){return 'err no-captcha';}"
            + "var jq=window.jQuery;var inst=jq&&jq('#sliderDiv').data('lgb.SliderCaptcha');"
            + "if(!inst||!inst.x){return 'err no-inst';}"
            + "var target=inst.x;var slider=document.querySelector('#sliderDiv .slider');"
            + "if(!slider){return 'err no-handle';}"
            + "var r=slider.getBoundingClientRect();var sx=r.left+r.width/2,sy=r.top+r.height/2;"
            + "function fire(el,type,x,y){el.dispatchEvent(new MouseEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y,view:window}));}"
            + "fire(slider,'mousedown',sx,sy);var steps=22,k=0;"
            + "var timer=setInterval(function(){k++;fire(document,'mousemove',sx+target*k/steps,sy+(k%3));"
            + "if(k>=steps){clearInterval(timer);setTimeout(function(){fire(document,'mouseup',sx+target,sy);},40);}},25);"
            + "return 'ok drag '+target;})()";

    /**
     * 电费页：校区 4 → 楼栋 → 等房间列表刷出来 → 房间 → 金额 → 下单。
     * 三段下拉的 id 固定是 schoolid / building / room，金额框 #payAmt。
     * 只要有一环没就绪就返回 wait，让外层下一拍再试。
     */
    private static String prefillJs(String bName, String rName, String amount) {
        return "(function(){"
                + "function setVal(el,v){if(!el)return;var proto=el.tagName==='SELECT'?window.HTMLSelectElement.prototype:window.HTMLInputElement.prototype;"
                + "var d=Object.getOwnPropertyDescriptor(proto,'value');if(d&&d.set){d.set.call(el,v);}else{el.value=v;}"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));}"
                + "var b=" + q(bName) + ",r=" + q(rName) + ",amt=" + q(amount) + ";"
                + "var s=document.querySelector('#schoolid'),bd=document.querySelector('#building'),rm=document.querySelector('#room');"
                + "if(!s||!bd||!rm){return 'wait no-form';}"
                + "if(s.value!=='4'){setVal(s,'4');return 'wait set-school';}"
                + "if(!bd.options.length){return 'wait no-building';}"
                + "if(bd.value===''||bd.selectedIndex<=0){"
                + "for(var i=0;i<bd.options.length;i++){if(bd.options[i].text.replace(/\\s/g,'')===b){setVal(bd,bd.options[i].value);return 'wait set-building';}}"
                + "return 'err no-b';}"
                + "if(!rm.options.length||rm.options.length<2){return 'wait no-room';}"
                + "if(rm.selectedIndex<=0){"
                + "for(var j=0;j<rm.options.length;j++){if(rm.options[j].text.replace(/\\s/g,'')===r){setVal(rm,rm.options[j].value);return 'wait set-room';}}"
                + "return 'err no-r';}"
                + "var a=document.querySelector('#payAmt');"
                + "if(!a){return 'wait no-amt';}"
                + "if(a.value!==amt){setVal(a,amt);return 'wait set-amt';}"
                + "var n=[].slice.call(document.querySelectorAll('button,input[type=button],a'))"
                + ".filter(function(x){return /\\u4e0b\\u4e00\\u6b65/.test(x.innerText||x.value||'');})[0];"
                + "if(!n){return 'wait no-next';}"
                + "window.__oc=window.confirm;window.confirm=function(){return true;};"
                + "try{window.pay?window.pay():n.click();}catch(e){window.confirm=window.__oc;return 'err '+e;}"
                + "setTimeout(function(){window.confirm=window.__oc;},1500);"
                + "return 'ok ordered';"
                + "})()";
    }

    private static String q(String s) {
        try { return JSONObject.quote(s == null ? "" : s); } catch (Exception e) { return "\"\""; }
    }

    @Override
    public void onBackPressed() {
        running = false;
        setResult(RESULT_CANCELED, new Intent());
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        running = false;
        ui.removeCallbacksAndMessages(null);
        try { if (web != null) { web.stopLoading(); web.destroy(); } } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
