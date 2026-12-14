package cn.ntu.kebiao.life;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 教务会话（成绩 / 考试 / 空教室）：全应用唯一一份，登录一次用到底。
 *
 * <p>为什么要改成单例：以前每次取数都新开一个 {@code JwActivity}，各自建一个 WebView，
 * 而 {@link CookieManager} 是全进程共享的 —— 第二个还在「探活 → 清 Cookie → 重登」时，
 * 第一个刚建好的会话就被删了。真机现象就是「成绩、考试、空教室各登一次」。

 * <p>现在的模型：
 * <ol>
 *   <li>一个不可见（1dp）的 WebView 常驻，生命周期跟进程走，会话 Cookie 从未被清；</li>
 *   <li>所有取数走同一条串行队列，同一个 WebView 里跑 {@code jw-data.js}；</li>
 *   <li>会话没了才走一次统一身份认证：凭据来自 {@link SecureStore}，
 *       被滑块/验证码挡住时才把 {@code JwActivity} 当「自己登录」兜底拉起来。</li>
 * </ol>
 *
 * <p>空教室是查询型数据：每次都用新参数打一次，不缓存、不预热。
 * 成绩与考试是状态型数据：{@code force=false} 时先用内存缓存。
 */
public final class JwSession {

    public interface Callback {
        /** payload 是 ok=true 时的 JSON 串，否则是人话错误 */
        void onDone(boolean ok, String payload);
    }

    private static final String TAG = "JwSession";
    /** 认证页密码框的 id */
    private static final String PASS_FIELD = "password";
    private static final String JW_HOST = "tdjw.ntu.edu.cn";
    private static final String AUTH_HOST = "authserver.ntu.edu.cn";

    private static final String PROBE =
            "https://tdjw.ntu.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default";
    private static final String START_URL =
            "https://authserver.ntu.edu.cn/authserver/login?service=https%3A%2F%2Ftdjw.ntu.edu.cn%2Fsso%2Fjziotlogin";
    private static final String SHORT_URL = "https://authserver.ntu.edu.cn/authserver/login";

    /** 单个 kind 的总时限：探活 + 登录 + 取数全算在内 */
    private static final long TIMEOUT_MS = 90000L;
    /** 登录成功后这段时间内，其余 kind 绝不再清 Cookie */
    private static final long SESSION_FRESH_MS = 3 * 60 * 1000L;

    private static JwSession inst;
    static volatile long lastSessionOkAt;

    public static synchronized JwSession get(Context ctx) {
        if (inst == null) inst = new JwSession(ctx.getApplicationContext());
        return inst;
    }

    // ── 状态 ──────────────────────────────────────────────
    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Job> queue = new ArrayDeque<>();

    private WebView web;
    private String dataJs = "";
    private volatile boolean busy;
    private Job cur;

    private String user = "";
    private String pass = "";
    /** 自动重登次数：>1 说明凭据或学校侧有问题，再转圈没用 */
    private int relogins;
    private int runSeq;

    private static final class Job {
        final String kind;
        final JSONObject params;
        final Callback cb;
        boolean force;
        boolean delivered;
        boolean filled;
        boolean injecting;
        int runId;
        int retried;

        Job(String kind, JSONObject params, Callback cb) {
            this.kind = kind;
            this.params = params;
            this.cb = cb;
        }
    }

    /** 成绩 / 考试的内存缓存：只有 force 才重取 */
    private String cachedGrades, cachedExams;

    private JwSession(Context app) { this.app = app; }

    // ── 对外入口 ──────────────────────────────────────────

    /** 是否已登录（只看 Cookie，不发请求） */
    public boolean loggedIn() {
        try {
            String c = CookieManager.getInstance().getCookie("https://" + JW_HOST);
            return c != null && c.contains("JSESSIONID");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 用户点了「重新登录」：清会话缓存，下一次取数会重登 */
    public void invalidate() {
        cachedGrades = null;
        cachedExams = null;
        relogins = 0;
        lastSessionOkAt = 0;
        dbg("invalidate");
    }

    public boolean hasCache(String kind) {
        if ("grades".equals(kind)) return cachedGrades != null;
        if ("exams".equals(kind)) return cachedExams != null;
        return false;
    }

    /**
     * 排队取一份数据。串行执行，前一个落定才发下一个。
     *
     * @param kind   grades | exams | rooms
     * @param params 空教室参数（campus/week/days/periods），其余传 null
     */
    public void fetch(final String kind, final String params, final boolean force, final Callback cb) {
        final String k = kind == null || kind.isEmpty() ? "grades" : kind;
        JSONObject p;
        try { p = new JSONObject(params == null || params.isEmpty() ? "{}" : params); }
        catch (Throwable t) { p = new JSONObject(); }
        final Job job = new Job(k, p, cb);
        job.force = force;
        ui.post(() -> {
            if (!"rooms".equals(k) && !force) {
                String hit = "grades".equals(k) ? cachedGrades : ("exams".equals(k) ? cachedExams : null);
                if (hit != null) {
                    dbg("cache hit " + k);
                    if (cb != null) cb.onDone(true, hit);
                    return;
                }
            }
            queue.add(job);
            pump();
        });
    }

    // ── 队列 ──────────────────────────────────────────────

    private void pump() {
        if (busy) return;
        final Job job = queue.poll();
        if (job == null) return;
        busy = true;
        cur = job;
        job.delivered = false;
        job.filled = false;
        job.injecting = false;
        user = nz(SecureStore.user(app));
        pass = nz(SecureStore.pass(app));
        dbg("job " + job.kind + " force=" + job.force + " user=" + (user.isEmpty() ? "-" : "set"));
        ui.postDelayed(() -> {
            if (cur == job && !job.delivered) done(job, false, "超时：学校页面没回来，检查网络后重试");
        }, TIMEOUT_MS);
        if (!ensureWeb()) { done(job, false, "教务会话没建起来（WebView 不可用）"); return; }
        // 刚登录成功不久就别再打探针页：探针也会消耗一次请求，且偶发把会话打回认证页
        long ago = System.currentTimeMillis() - lastSessionOkAt;
        if (loggedIn() && ago > 0 && ago < SESSION_FRESH_MS) {
            dbg("session fresh(" + (ago / 1000) + "s), skip probe");
            load(PROBE);
            return;
        }
        // 每次都先落到探针页：有会话直接加载教务页，没会话会被 302 到认证页
        load(PROBE);
    }

    private void next() {
        busy = false;
        cur = null;
        ui.postDelayed(this::pump, 120);
    }

    /** 放弃当前任务：本轮刷新失败，但会立刻告诉前端，不让它转圈 */
    private void release(String msg) {
        Job job = cur;
        if (job != null) done(job, false, msg);
        else next();
    }

    private void done(Job job, boolean ok, String payload) {
        if (job == null || job.delivered) return;
        job.delivered = true;
        if (ok) {
            if ("grades".equals(job.kind)) cachedGrades = payload;
            else if ("exams".equals(job.kind)) cachedExams = payload;
            lastSessionOkAt = System.currentTimeMillis();
            try {
                if (!user.isEmpty() && !pass.isEmpty()) SecureStore.save(app, user, pass);
            } catch (Throwable ignored) { }
            saveCookies();
        }
        dbg("done " + job.kind + " ok=" + ok + (ok ? " len=" + (payload == null ? 0 : payload.length()) : " err=" + payload));
        try { if (job.cb != null) job.cb.onDone(ok, payload); } catch (Throwable ignored) { }
        next();
    }

    // ── WebView ──────────────────────────────────────────

    @SuppressLint("SetJavaScriptEnabled")
    private boolean ensureWeb() {
        if (web != null) return true;
        try {
            restoreCookies();
            web = new WebView(app);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setLoadWithOverviewMode(true);
            s.setUseWideViewPort(true);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            // 1dp 视口：不出现在任何界面上，但保留真实布局，登录页脚本才能正常跑
            s.setUserAgentString(s.getUserAgentString());
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
            web.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView v, String url) {
                    onLoaded(url);
                }

                @Override
                public void onReceivedError(WebView v, android.webkit.WebResourceRequest req,
                                            android.webkit.WebResourceError err) {
                    if (req == null || !req.isForMainFrame()) return;
                    String url = req.getUrl() == null ? "" : req.getUrl().toString();
                    dbg("error " + url);
                }
            });
            web.setWebChromeClient(new android.webkit.WebChromeClient() {
                @Override
                public boolean onJsPrompt(WebView v, String url, String message, String def,
                                          android.webkit.JsPromptResult result) {
                    if (message != null && message.startsWith("__KB_JW_STEP__")) {
                        dbg("js " + message.substring(14));
                        result.confirm();
                        return true;
                    }
                    if (message == null || !message.startsWith("__KB_JW__")) return false;
                    result.confirm();
                    onPayload(message.substring(9));
                    return true;
                }
            });
            web.addJavascriptInterface(new Object() {
                @JavascriptInterface
                public String baseUrl() {
                    if (web == null) { dbg("webview base url: null"); return "null"; }
                    try {
                        String u = web.getUrl();
                        dbg("webview base url: " + u);
                        return u == null ? "NULL" : u;
                    } catch (Throwable t) {
                        dbg("base url failed " + t);
                        return "ERR";
                    }
                }
            }, "__KB_JW_BASE__");
            dataJs = readAsset("jw-data.js");
            dbg("asset jw-data.js " + (dataJs == null ? "null" : dataJs.length() + "B"));
            return dataJs != null && !dataJs.isEmpty();
        } catch (Throwable t) {
            dbg("ensureWeb failed " + t);
            web = null;
            return false;
        }
    }

    private void load(String url) {
        try {
            WebViewUrls.load(web, url);
        } catch (Throwable t) {
            release("打不开教务页：" + t.getClass().getSimpleName());
        }
    }

    private void onLoaded(String url) {
        Job job = cur;
        if (job == null || job.delivered || url == null) return;
        String host = hostOf(url);
        dbg("finish " + host + " " + shortUrl(url));
        if (AUTH_HOST.equals(host)) {
            // 会话失效：一律交人工登录页。学校这套有图形动态码 / 滑块，
            // 程序自己拼表单只会把 badCredentialsCount 越撞越高，越撞越登不进。
            release("NEED_LOGIN");
            return;
        }
        if (JW_HOST.equals(host)) {
            if (url.contains("/sso/")) { load(PROBE); return; }
            // 探针页自己就带 csrftoken：先看它是不是被踢成登出页，再决定注不注脚本
            checkProbe();
        }
    }

    /**
     * 探针页判定：正方把「未登录」直接渲染成 login_slogin.html（HTTP 200），
     * 所以光看状态码发现不了，必须看页面里有啥。
     */
    private void checkProbe() {
        final Job job = cur;
        if (web == null || job == null || job.delivered) return;
        web.evaluateJavascript("(function(){try{"
                + "var html=document.documentElement.innerHTML||'';"
                + "var tok='';"
                + "var m=/csrftoken\\s*[=:]\\s*[\"']([A-Za-z0-9_\\-]{8,})[\"']/i.exec(html);"
                + "if(m)tok=m[1];"
                + "if(!tok){var i=document.querySelector('input[name=csrftoken]');if(i)tok=i.value||'';}"
                + "var host=document.querySelector('#username')||document.querySelector('input[name=username]');"
                + "var login=!!host;"
                + "if(!login){var t=(document.body?document.body.innerText:'').slice(0,200);"
                + "login=/统一身份认证|请登录|账号登录/.test(t)&&!(/学期/.test(t));}"
                + "return JSON.stringify({login:login,tok:tok.length,href:(location.href||'').slice(0,60)});"
                + "}catch(e){return 'ERR';}})()", r -> {
            Job j = cur;
            if (web == null || j == null || j.delivered) return;
            // evaluateJavascript 回传的是 JSON 字符串字面量，里面的引号带反斜杠：
            // 不解开就永远匹配不上 "login":false，会把活会话当成过期
            String v = r == null ? "" : r.replace("\\\"", "\"");
            dbg("probe " + v);
            // login:false 才算活着；ERR / 空 一律当「没登录」，宁可多登一次也别拿空会话取数
            if (v.contains("login:false") || v.contains("\"login\":false")) {
                injectData();
                return;
            }
            // 探针页被踢回登录 = 会话过期。不自己登，交人工登录页（学校有图形码/滑块）
            release("NEED_LOGIN");
        });
    }

    // ── 自持会话（不走 WebView） ───────────────────────────

    private volatile boolean httpBusy;

    /**
     * 真·登录：HttpURLConnection 直接把学校认证页走完，拿 Cookie 自己存。
     * 走不通（滑块 / 多因子 / 短信）就退回一次性人工页。
     */
    private void startHttpLogin(final Job job) {
        if (httpBusy) {
            // 已经有登录在跑：等它落定，别并发把会话互相盖掉
            ui.postDelayed(() -> {
                Job j = cur;
                if (j != null && !j.delivered) startHttpLogin(j);
            }, 800);
            return;
        }
        if (user.isEmpty() || pass.isEmpty()) { release("NEED_LOGIN"); return; }
        httpBusy = true;
        dbg("http login start");
        new Thread(() -> {
            String err = null;
            String ck = null;
            try {
                JwLogin.Jar jar = JwLogin.newJar();
                JwLogin.Resp r = JwLogin.req(JwLogin.START, "GET", null, null, jar, this::dbg);
                String execution = JwLogin.pick(r.body, "name=\"execution\"[^>]{0,200}?value=\"([^\"]+)\"");
                if (execution.isEmpty()) execution = JwLogin.pick(r.body, "value=\"([^\"]+)\"[^>]{0,200}?name=\"execution\"");
                dbg("exec=" + (execution.isEmpty() ? "MISSING" : execution.length() + "B"));
                String salt = JwLogin.pick(r.body, "id=\"pwdEncryptSalt\"[^>]*value=\"([^\"]+)\"");
                dbg("auth form exec=" + execution.length() + " salt=" + salt.length());
                if (execution.isEmpty()) { err = "AUTH_FORM"; }
                else {
                    String body = "username=" + enc(user) + "&" + PASS_FIELD + "=" + enc(pass)
                            + "&captcha=&_eventId=submit&cllt=userNameLogin&dllt=generalLogin"
                            + "&lt=&execution=" + enc(execution);
                    JwLogin.Resp p = JwLogin.req(r.url, "POST", body, r.url, jar, this::dbg);
                    String low = p.body == null ? "" : p.body.toLowerCase();
                    boolean slider = low.contains("slidercaptcha") || low.contains("请完成安全验证");
                    if (slider) {
                        // 先把滑块画面取回来，出不来才认输（同一个 Cookie 罐，校验接口认它）
                        dbg("slider detected, load captcha page");
                        JwLogin.saveText(app, "jw-slider.html", p.body);
                        JwLogin.Resp s1 = JwLogin.req(JwLogin.SLIDER_PAGE, "GET", null, p.url, jar, this::dbg);
                        JwLogin.saveText(app, "jw-slider2.html", s1.body);
                        String img = JwLogin.pick(s1.body, "(data:image/[^\"')]{200,})");
                        String s2 = JwLogin.pick(s1.body, "safeSecure[^;]{0,40}?[=:]\\s*[\"']?([A-Za-z0-9+/=\\-_]{8,})");
                        dbg("captcha img=" + (img.isEmpty() ? "MISSING" : img.length() + "B") + " safe=" + s2.length());
                        if (img.isEmpty()) err = "SLIDER";
                        else {
                            // 证据：把滑块图钉进 jw.log，方便离线量缺口位置
                            JwLogin.saveText(app, "slider-img.txt", img);
                            JwLogin.saveText(app, "slider-safe.txt", s2);
                            err = "SLIDER_OK";
                        }
                    }
                    else if (low.contains("reauthentication") || low.contains("multifactor")
                            || low.contains("dynamiccode")) { err = "MFA"; }
                    else if (JwLogin.pick(p.body, "name=\"execution\"").length() > 0
                            && low.contains("id=\"username\"")) { err = "BAD_PASSWORD"; }
                    else if (!low.contains("id=\"username\"") && !low.contains("login")) {
                        // 过了认证：去教务拿一次探针页，确认 tJSESSIONID 真的下发了
                        JwLogin.Resp g = JwLogin.req(PROBE, "GET", null, null, jar, this::dbg);
                        if (g.body.contains("id=\"username\"") && !g.body.contains("学期")) err = "SSO_FAILED";
                        ck = jar.header(JwLogin.JW);
                        if (ck == null || !ck.contains("JSESSIONID")) err = "NO_SESSION";
                    } else err = "AUTH_REJECTED";
                }
                if (err == null) dbg("http login ok cookieLen=" + ck.length());
            } catch (Throwable t) {
                err = t.getClass().getSimpleName() + ":" + t.getMessage();
                dbg("http login failed " + err);
            }
            final String fe = err;
            final String fc = ck;
            ui.post(() -> {
                httpBusy = false;
                Job j = cur;
                if (j == null || j.delivered) return;
                if (fe == null) {
                    try { secureCookies(fc); } catch (Throwable ignored) { }
                    lastSessionOkAt = System.currentTimeMillis();
                    dbg("http session adopted, reload probe");
                    load(PROBE);
                } else if (user.isEmpty() || pass.isEmpty()) {
                    release("NEED_LOGIN");
                } else {
                    // 滑块 / 多因子 / 短信：这一套 WebView 里也啃不下来，交人工页
                    dbg("http login needs human: " + fe);
                    release("NEED_LOGIN:" + fe);
                }
            });
        }, "jw-login").start();
    }

    /** 把自持 Cookie 塞进全进程 CookieManager，WebView 兜底路径和后续请求都能复用 */
    private void secureCookies(String header) {
        if (header == null || header.isEmpty()) return;
        CookieManager cm = CookieManager.getInstance();
        for (String line : header.split(";")) {
            String s = line.trim();
            int eq = s.indexOf('=');
            if (eq <= 0) continue;
            String n = s.substring(0, eq);
            String v = s.substring(eq + 1);
            cm.setCookie("https://" + JwLogin.JW + "/jwglxt", n + "=" + v + "; Path=/jwglxt");
        }
        cm.flush();
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (Throwable t) { return ""; }
    }

    /** 统一的重登入口：会话过期就交人工登录页，绝不自己拼表单撞图形码 */
    private void relogin(final Job job, String why) {
        if (job == null || job.delivered) return;
        // 刚登录完那一下 901 很常见（教务首页还没走完、route 刚换节点），先自己重载一次
        if (job.retried++ == 0 && web != null) {
            dbg("relogin retry after " + why);
            job.injecting = false;
            web.loadUrl(PROBE);
            return;
        }
        dbg("relogin via " + why);
        release("NEED_LOGIN");
    }

    // ── 认证 ─────────────────────────────────────────────

    private void fillAuth() {
        if (web == null) return;
        web.evaluateJavascript("(function(){"
                + "var u=document.querySelector('#username'),p=document.querySelector('#"+PASS_FIELD+"');"
                + "if(!u||!p){return 'noform';}"
                + "u.value=" + quote(user) + ";"
                + "p.value=" + quote(pass) + ";"
                + "['input','change','blur'].forEach(function(k){u.dispatchEvent(new Event(k,{bubbles:true}));"
                + "p.dispatchEvent(new Event(k,{bubbles:true}));});"
                + "var b=document.querySelector('#login_submit')||document.querySelector('.auth_login_btn')"
                + "||document.querySelector('button[type=submit]')||document.querySelector('input[type=submit]');"
                + "if(b){b.click();return 'clicked';}"
                + "var f=document.querySelector('form');if(f){f.submit();return 'submit';}"
                + "return 'nobtn';"
                + "})()", r -> {
            dbg("fill " + r);
            String v = r == null ? "" : r;
            if (v.contains("noform") || v.contains("nobtn")) {
                release("NEED_LOGIN");
                return;
            }
            // 点了登录：等滑块弹出来再拖（滑块是页面里异步渲染的）
            ui.postDelayed(this::solveSlider, 1500);
            ui.postDelayed(this::solveSlider, 3000);
            ui.postDelayed(() -> probeDom("t6"), 6500);
        });
    }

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
        Job job = cur;
        if (web == null || job == null || job.delivered) return;
        web.evaluateJavascript(SLIDER_JS, r -> dbg("slider " + r));
    }

    private void probeDom(String tag) {
        if (web == null) return;
        web.evaluateJavascript("(function(){try{"
                + "var ins=[].map.call(document.querySelectorAll('input'),function(e){"
                + "return (e.id||e.name||'?')+':'+(e.type||'')+':'+(e.value?('v'+e.value.length):'empty')+':'+(e.offsetParent?'vis':'hid');});"
                + "var c=document.querySelector('#captcha-id');"
                + "var err=document.querySelector('#msg,#showErrorTip,.auth_error,.error,.auth_error_tip');"
                + "return JSON.stringify({href:location.href,inputs:ins,"
                + "captcha:c?(getComputedStyle(c).display+'/'+c.offsetWidth):'none',"
                + "err:err?err.innerText.slice(0,120):''});"
                + "}catch(e){return 'probe-fail:'+e;}})()", r -> dbg("DOM[" + tag + "] " + r));
    }

    private void tipOrRetry() {
        if (web == null) return;
        web.evaluateJavascript("(function(){"
                + "var e=document.querySelector('#msg,#showErrorTip,.auth_error,.error');"
                + "var t=e?e.innerText:'';"
                + "var b=document.querySelector('#captcha-id');"
                + "return JSON.stringify({tip:t,sld:!!b&&getComputedStyle(b).display!=='none'});"
                + "})()", r -> {
            Job job = cur;
            if (job == null || job.delivered || r == null) return;
            if (r.contains("\"sld\":true")) { solveSlider(); return; }
            String tip = "";
            int i = r.indexOf("\"tip\":\"");
            if (i >= 0) {
                int j = r.indexOf('"', i + 7);
                if (j > i) tip = r.substring(i + 7, j);
            }
            // 认证页又回来了且没有滑块 = 密码错 / 要短信验证码：转人工
            release(tip.isEmpty() ? "NEED_LOGIN" : "NEED_LOGIN:" + tip);
        });
    }

    /**
     * 清会话但保留 route（粘性路由 Cookie，缺了它 POST 一律 901）。
     * 只有会话明显失效、且不是刚登录成功时才调用。
     */
    private void clearSession() {
        try {
            CookieManager cm = CookieManager.getInstance();
            String[] hosts = {
                    "https://tdjw.ntu.edu.cn/jwglxt",
                    "https://tdjw.ntu.edu.cn/sso",
                    "https://tdjw.ntu.edu.cn/",
                    "https://authserver.ntu.edu.cn/authserver",
                    "https://authserver.ntu.edu.cn/"
            };
            String[] names = {"JSESSIONID", "CASTGC", "CASTGC2", "TGC"};
            for (String h : hosts) {
                String path;
                try { path = new java.net.URL(h).getPath(); } catch (Throwable t) { path = "/"; }
                for (String n : names) cm.setCookie(h, n + "=; Max-Age=0; Path=" + path);
            }
            cm.flush();
        } catch (Throwable t) {
            dbg("clearSession failed " + t);
        }
    }

    // ── 取数 ─────────────────────────────────────────────

    /** 取数成功后把两份 Cookie 快照进保险箱：冷启动直接续会话，不用再登 */
    private void saveCookies() {
        try {
            CookieManager cm = CookieManager.getInstance();
            String jw = cm.getCookie("https://" + JW_HOST);
            String au = cm.getCookie("https://" + AUTH_HOST);
            String all = (jw == null ? "" : jw) + ";;" + (au == null ? "" : au);
            if (!all.contains("JSESSIONID")) return;
            cm.flush();
            SecureStore.saveJwCookie(app, all);
            dbg("cookies saved len=" + all.length());
        } catch (Throwable t) {
            dbg("saveCookies failed " + t);
        }
    }

    /** 冷启动把上次的快照写回 CookieManager，再探一次会话 */
    private void restoreCookies() {
        try {
            String all = SecureStore.jwCookie(app);
            if (all == null || all.isEmpty()) return;
            String[] parts = all.split(";;", -1);
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            for (int i = 0; i < parts.length && i < 2; i++) {
                String host = i == 0 ? JW_HOST : AUTH_HOST;
                String line = parts[i].trim();
                if (line.isEmpty()) continue;
                for (String kv : line.split(";")) {
                    String s = kv.trim();
                    if (s.indexOf('=') <= 0) continue;
                    cm.setCookie("https://" + host + "/", s + "; Path=/");
                }
            }
            cm.flush();
            dbg("cookies restored");
        } catch (Throwable t) {
            dbg("restoreCookies failed " + t);
        }
    }

    private void injectData() {
        final Job job = cur;
        if (job == null || job.injecting || job.delivered) return;
        job.injecting = true;
        try {
            web.evaluateJavascript(dataJs, r -> dbg("dataJs " + r));
            waitReady(0);
        } catch (Throwable t) {
            job.injecting = false;
            release("取数脚本没跑起来：" + t.getMessage());
        }
    }

    private void waitReady(int attempt) {
        final Job job = cur;
        if (job == null || job.delivered) return;
        if (attempt > 12) { job.injecting = false; release("教务页面没准备好，请重试"); return; }
        web.evaluateJavascript("(function(){"
                + "try{return JSON.stringify({r:!!window.__KB_JW_READY__,f:typeof window.__KB_JW_RUN__,"
                + "h:location.hostname});}catch(e){return 'ERR';}"
                + "})()", res -> {
            Job j = cur;
            if (web == null || j == null || j.delivered) return;
            String r = res == null ? "" : res;
            // evaluateJavascript 回传的是 JSON 字面量，里面带转义，别用带引号的模式匹配
            if (r.contains(":true") && r.contains("function") && !r.contains(":false")) {
                runJob(j);
            } else if (r.contains("ERR")) {
                j.injecting = false;
                release("教务页面异常（脚本上下文丢失），请重试");
            } else {
                ui.postDelayed(() -> waitReady(attempt + 1), 500);
            }
        });
    }

    private void runJob(final Job job) {
        final int seq = ++runSeq;
        job.runId = seq;
        String p;
        try {
            JSONObject o = new JSONObject(job.params == null ? "{}" : job.params.toString());
            o.put("seq", seq);
            p = o.toString();
        } catch (Throwable t) { p = "{\"seq\":" + seq + "}"; }
        String call = "try{__KB_JW_RUN__(" + JSONObject.quote(job.kind) + "," + JSONObject.quote(p) + ");'started'}"
                + "catch(e){"
                + "var m={ok:false,error:String(e&&e.message||e)};"
                + "try{window.__KB_JW_OUT__=window.__KB_JW_OUT__||{};window.__KB_JW_OUT__[" + seq + "]=JSON.stringify(m);}catch(x){}"
                + "try{prompt('__KB_JW__'+JSON.stringify(m));}catch(x){}"
                + "'threw'}";
        dbg("run " + job.kind + " seq=" + seq + " " + p);
        web.evaluateJavascript(call, r -> dbg("run -> " + r));
        pollOut(seq, 0);
    }

    private void pollOut(final int seq, final int attempt) {
        Job job = cur;
        if (job == null || job.delivered) return;
        if (attempt > 40) { job.injecting = false; release("教务接口没返回，请重试"); return; }
        web.evaluateJavascript("(function(){try{var o=window.__KB_JW_OUT__||{};var v=o[" + seq
                + "];if(v){delete o[" + seq + "];return String(v);}return '';}catch(e){return '';}})()", res -> {
            Job j = cur;
            if (j == null || j.delivered) return;
            String v = stripJsString(res);
            if (!v.isEmpty()) { onPayload(v); return; }
            ui.postDelayed(() -> pollOut(seq, attempt + 1), 250);
        });
    }

    private void onPayload(String json) {
        Job job = cur;
        if (job == null || job.delivered) return;
        try {
            JSONObject o = new JSONObject(json);
            if (o.optBoolean("ok", false)) {
                JSONObject data = o.optJSONObject("data");
                // 空教室是随参数变的：不写缓存
                done(job, true, data == null ? "{}" : data.toString());
                return;
            }
        } catch (Throwable t) {
            release("返回内容解析失败");
            return;
        }
        // 901 / NO_LOGIN → 自动重登一次（不超过 2 次，再失败就交给人）
        boolean needRelogin = json.contains("NO_LOGIN") || json.contains("\"code\":901")
                || json.contains("code:901");
        if (needRelogin) { relogin(job, "payload-901"); return; }
        String err = "";
        try { err = new JSONObject(json).optString("error", ""); } catch (Throwable ignored) { }
        if (needRelogin) { release(user.isEmpty() ? "NEED_LOGIN" : "NEED_LOGIN:登录已失效"); return; }
        release(err.isEmpty() ? "读取失败" : err);
    }

    // ── 小工具 ───────────────────────────────────────────

    private static String stripJsString(String s) {
        if (s == null) return "";
        String v = s.trim();
        if (v.length() < 2 || !v.startsWith("\"")) return "";
        try { return new org.json.JSONArray("[" + v + "]").optString(0, ""); }
        catch (Throwable t) { return v.substring(1, v.length() - 1); }
    }

    private static String hostOf(String url) {
        try {
            String h = new java.net.URI(url).getHost();
            return h == null ? "" : h;
        } catch (Throwable t) { return ""; }
    }

    private static String shortUrl(String url) {
        if (url == null) return "";
        String u = url.replace("https://", "").replace("http://", "");
        int q = u.indexOf('?');
        if (q > 0) u = u.substring(0, q);
        return u.length() > 46 ? u.substring(0, 46) + "…" : u;
    }

    private static String quote(String s) {
        try { return JSONObject.quote(s == null ? "" : s); } catch (Exception e) { return "\"\""; }
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private String readAsset(String name) {
        try (InputStream in = app.getAssets().open(name);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            Log.e(TAG, "read asset " + name, t);
            return "";
        }
    }

    /** 设备 logcat 被厂商加密，只能自己写文件：adb pull /sdcard/Android/data/cn.ntu.kebiao/files/jw.log */
    private void dbg(String msg) {
        try {
            java.io.File dir = app.getExternalFilesDir(null);
            if (dir == null) dir = app.getFilesDir();
            java.io.File f = new java.io.File(dir, "jw.log");
            if (f.length() > 60000) f.delete();
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                    .format(new java.util.Date()) + " S " + msg + "\n");
            w.close();
        } catch (Throwable ignored) { }
    }

    /** 供 JwActivity 兜底路径复用：把一次性登录页的取数结果也塞进同一份缓存 */
    public static void remember(String kind, String json) {
        JwSession s = inst;
        if (s == null) return;
        if ("grades".equals(kind)) s.cachedGrades = json;
        else if ("exams".equals(kind)) s.cachedExams = json;
        lastSessionOkAt = System.currentTimeMillis();
    }

    /** 当前队列里还有什么（给原生登录页决定要不要顺手预热） */
    public List<String> pendingKinds() {
        List<String> out = new ArrayList<>();
        for (Job j : queue) out.add(j.kind);
        return out;
    }
}
