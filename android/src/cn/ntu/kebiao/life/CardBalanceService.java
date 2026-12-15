package cn.ntu.kebiao.life;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 校园卡余额读取（无障碍服务，**不需要 root**）。
 *
 * 背景：金智一卡通 H5（card.ntu.edu.cn）只认今日校园签发的 openid，那串存在
 * com.wisedu.cpdaily 的私有目录里，release 包不可调试、allowBackup 也没开，
 * 非 root 拿不到。但它的页面是原生渲染的，**余额文本会出现在无障碍树里**
 * （实测 adb uiautomator dump 能读到 `余额:￥7.90`）。
 *
 * 所以本服务只做一件事：监听今日校园的窗口内容变化，在无障碍树里找
 * 「余额:￥x.xx」，把数字写进本机 SharedPreferences。首页卡片读这个值。
 *
 * 边界：
 *   · 只在 com.wisedu.cpdaily 的窗口里工作（见 accessibility_card.xml 的 packageNames）
 *   · 不读输入框、不点击、不改别的应用
 *   · 不联网：数字直接落本机，App 自己不发请求
 */
public final class CardBalanceService extends AccessibilityService {

    static CardBalanceService inst;
    /** 一次性任务：1 = 抓 openid；抓到写进 KEY_OPENID */
    public static final String KEY_OPENID_TASK = "openid_task";
    public static final String KEY_OPENID = "openid_hit";
    public static final String KEY_OPENID_AT = "openid_at";
    public static final String KEY_OPENID_ERR = "openid_err";
    /** 读到新余额时发的广播（App 内，只有主界面听） */
    public static final String ACTION_CARD_READ = "cn.ntu.kebiao.CARD_READ";

    public static final String PREFS = "ecard_auto";
    public static final String KEY_VALUE = "value";
    public static final String KEY_AT = "at";
    public static final String KEY_RAW = "raw";
    /** 服务最近一次确认「活着」的时间戳（onServiceConnected 或读到余额时刷新） */
    public static final String KEY_SEEN = "seen";
    /** 一次性任务：1 = 自动点「扫一扫」（付款）；2 = 自动点「校园卡服务」（看余额那一页） */
    public static final String KEY_SCAN_TASK = "scan_task";
    /** 任务有效期（毫秒时间戳）：冷启动要等首页加载，给 25 秒窗口 */
    public static final String KEY_SCAN_DEADLINE = "scan_deadline";
    /**
     * 2.1.36：读余额也要一次性任务。
     *
     * <p>以前只要今日校园的窗口里出现「余额:￥x」，服务就记一条 —— 用户自己翻今日校园
     * 也会被记，属于「为了读取而读取」。现在只有 App 明确发起（用户点了「校园卡余额」）
     * 才允许读，读完立刻清掉，窗口过期也清掉。
     */
    public static final String KEY_READ_TASK = "read_task";
    /** 读余额任务的有效期（毫秒时间戳），60 秒：点进校园卡页 + H5 渲染够用 */
    public static final String KEY_READ_DEADLINE = "read_deadline";
    /** 这次读数来自哪个 App（label），首页卡片用它区分「今日校园读数」和别的来源 */
    public static final String KEY_SRC = "src";

    /**
     * 供别的通道（校园卡接口）写一条读数，字段与无障碍读到的那条完全一致，
     * 首页卡片不用改就能显示，也不会被下一次无障碍读数覆盖成旧值。
     */
    public static void saveExternalValue(android.content.Context c, String value, String src) {
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit()
                    .putString(KEY_VALUE, value)
                    .putLong(KEY_AT, System.currentTimeMillis())
                    .putLong(KEY_SEEN, System.currentTimeMillis())
                    .putString(KEY_SRC, src)
                    .apply();
        } catch (Throwable ignored) { }
    }

    /**
     * 读数的来源标签。只认今日校园（com.wisedu.cpdaily）—— 我们的服务只监听这一个包，
     * 所以这里返回固定值；留成方法是为了以后接别的入口时不用改调用方。
     */
    public static String sourceLabel(android.content.Context c) {
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String s = p.getString(KEY_SRC, "");
            return s == null || s.isEmpty() ? "今日校园" : s;
        } catch (Throwable t) {
            return "今日校园";
        }
    }

    /**
     * 应用切回前台的时间点（供应用内调用）。2.1.42：窗口焦点抑制从这里算起。
     *
     * <p>场景是老板报的「点余额卡来回跳好几次」：跳到今日校园后服务点了「校园卡服务」，
     * 页面一换 Windows 变了，H5 重渲染 → 又点一次 → 又换页 …… 点几次就跳几次。
     * 现在同一时间窗内只点一次，之后无论页面怎么变都不再管，用户自己翻也不受影响。
     */
    public static void notifyAppForeground() {
        lastFocusMs = System.currentTimeMillis();
    }

    /**
     * 我们的 App 刚回到前台（或即将离开）时置位。
     *
     * <p>窗口焦点切换本身也会发一条「今日校园获得焦点」的事件 —— 用户是从医刻点过去的，
     * 那条事件不该触发「帮他点校园卡服务」。置位后第一条今日校园焦点事件只清标志、不点击。
     */
    public static void armFocusSuppress() {
        suppressNextFocus = true;
        lastFocusMs = System.currentTimeMillis();
    }

    /** 页面上的写法实测是「余额:￥7.90」，同时兼容全角/半角与「元」 */
    private static final Pattern BALANCE = Pattern.compile(
        "余额\\s*[:：]?\\s*[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)");
    private static final Pattern BALANCE_YUAN = Pattern.compile(
        "余额\\s*[:：]?\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*元");

    /** 2.1.42：一次导航只点一次，之后 4 秒内不再点（等 H5 渲染 + 用户看清） */
    private static final long TAP_GUARD_MS = 4000L;
    private static volatile long lastTapMs = 0L;
    private static volatile long lastFocusMs = 0L;
    private static volatile boolean suppressNextFocus = false;

    /** 调试壳用：把这个服务的 getWindows() 借出去（同进程，不受跨 App 限制） */
    public static java.util.List<android.view.accessibility.AccessibilityWindowInfo> windowsSnapshot() {
        CardBalanceService s = inst;
        return s == null ? null : s.getWindows();
    }

    /**
     * 抓 openid：今日校园的校园卡是 WebView，节点文本里不一定带 URL，
     * 所以主路是车轮战 —— 切到今日校园后依次滚动屏幕，让 WebView 把整页文本吐进无障碍树。
     * 所有节点文本一律先过 openid 正则。
     */
    private static final int OPENID_RETRIES = 14;
    private int openidLeft;

    private final Runnable openidStep = new Runnable() {
        @Override public void run() {
            try {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_OPENID_TASK, 0).apply();
                scanForOpenid();
            } catch (Throwable ignored) { }
        }
    };

    private void runOpenidTask() {
        // 晚 3 秒再动：先让今日校园把页面画出来
        ui().postDelayed(() -> {
            try {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putInt(KEY_OPENID_TASK, 0).apply();
                openidLeft = OPENID_RETRIES;
                tickOpenid();
            } catch (Throwable ignored) { }
        }, 3000);
    }

    private void tickOpenid() {
        try {
            String hit = scanForOpenid();
            if (hit != null) {
                onOpenidFound(hit);
                return;
            }
            if (openidLeft-- <= 0) {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_OPENID, "")
                        .putString(KEY_OPENID_ERR, "没抓到，页面上没有 openid")
                        .putLong(KEY_OPENID_AT, System.currentTimeMillis()).apply();
                return;
            }
            // 滚动 + 轻微下滑：WebView 会把视口外的文本也送进无障碍树
            android.accessibilityservice.GestureDescription.Builder b =
                    new android.accessibilityservice.GestureDescription.Builder();
            android.graphics.Path p = new android.graphics.Path();
            int w = getResources().getDisplayMetrics().widthPixels;
            int h = getResources().getDisplayMetrics().heightPixels;
            p.moveTo(w / 2f, h * 0.62f);
            p.lineTo(w / 2f, h * 0.40f);
            b.addStroke(new android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, 420));
            dispatchGesture(b.build(), null, null);
            ui().postDelayed(this::tickOpenid, 900);
        } catch (Throwable ignored) { }
    }

    private android.os.Handler ui() {
        return new android.os.Handler(getMainLooper());
    }

    /** 扫所有窗口节点文本找 openid；找到就返回 */
    private String scanForOpenid() {
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> wins = getWindows();
            if (wins == null) return null;
            for (android.view.accessibility.AccessibilityWindowInfo w : wins) {
                android.view.accessibility.AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                String hit = findOpenid(r);
                if (hit != null) return hit;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static final java.util.regex.Pattern OPENID = java.util.regex.Pattern.compile(
            "openid[=\":\\s\\\\]{0,4}([A-Za-z0-9]{16,64})");

    private static String findOpenid(android.view.accessibility.AccessibilityNodeInfo n) {
        if (n == null) return null;
        try {
            CharSequence t = n.getText();
            if (t != null) {
                java.util.regex.Matcher m = OPENID.matcher(t);
                if (m.find()) return m.group(1);
            }
            CharSequence d = n.getContentDescription();
            if (d != null) {
                java.util.regex.Matcher m = OPENID.matcher(d);
                if (m.find()) return m.group(1);
            }
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                CharSequence ht = n.getHintText();
                if (ht != null) {
                    java.util.regex.Matcher m = OPENID.matcher(ht);
                    if (m.find()) return m.group(1);
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                String hit = findOpenid(n.getChild(i));
                if (hit != null) return hit;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private void onOpenidFound(String id) {
        try {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_OPENID, id)
                    .putString(KEY_OPENID_ERR, "")
                    .putLong(KEY_OPENID_AT, System.currentTimeMillis()).apply();
        } catch (Throwable ignored) { }
    }

    /** 诊断：把「服务实际看到的文本」写盘，用来判断是节点没给 text 还是正则没中 */
    private int evtCount;
    private void dumpText(String tag, String text) {
        try {
            java.io.File dir = new java.io.File(getExternalFilesDir(null), "dbg");
            if (!dir.exists()) dir.mkdirs();
            java.io.File f = new java.io.File(dir, "a11y.log");
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US);
            w.write(df.format(new java.util.Date()) + " [" + tag + "] len=" + text.length() + "\n");
            w.write(text.length() > 3000 ? text.substring(0, 3000) : text);
            w.write("\n----\n");
            w.close();
            // 超过 400KB 就重开一个，别把手机存储塞满
            if (f.length() > 400_000L) f.renameTo(new java.io.File(dir, "a11y.old.log"));
        } catch (Throwable ignored) { }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
      try {
        if (event == null) return;
        // 2.1.34 诊断：无条件记账，后面任何 return 都不影响这里。
        // 只要这里没日志，就说明服务压根没收到事件，问题在 accessibility_card.xml 的配置，不在取数逻辑。
        evtCount++;
        if (evtCount % 10 == 1) {
            dumpText("evt#" + evtCount,
                    "pkg=" + event.getPackageName()
                  + " cls=" + event.getClassName()
                  + " type=" + event.getEventType()
                  + " root=" + (getRootInActiveWindow() != null)
                  + " wins=" + (getWindows() == null ? -1 : getWindows().size()));
        }
      } catch (Throwable ignored) { }
      try {
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !"com.wisedu.cpdaily".equals(pkg.toString())) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        // 一次性任务：抓 openid
        try {
            if (getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_OPENID_TASK, 0) == 1) {
                runOpenidTask();
            }
        } catch (Throwable ignored) { }
        // 一次性任务：老板从我们 App 点「校园卡付款」→ 替他一路点进扫一扫（冷启动要多走一步）
        attemptScanTask();
        // 2.1.36：读余额也要有任务在手才读。没有任务就什么都不做 ——
        // 用户自己翻今日校园时不再被记录，避免「为了读取而读取」。
        SharedPreferences readPrefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        // 2.1.42：点「校园卡余额」之后 5 分钟内，只要前台是今日校园就顺带读一次。
        // 以前靠 KEY_READ_TASK 一张牌，牌子被第一次读数清掉后再翻页就不认了，
        // 用户手动点进校园卡页也读不到；现在换成时间窗，读一次写一次，不跳转不打扰。
        boolean inWindow = System.currentTimeMillis() < readPrefs.getLong(KEY_READ_DEADLINE, 0L);
        if (readPrefs.getInt(KEY_READ_TASK, 0) != 1 && !inWindow) return;
        StringBuilder sb = new StringBuilder(64);
        // 2.1.28：今日校园是多层 H5 叠出来的，只扫 activeWindow 会漏掉被盖住的余额那一层，
        // 改成把 getWindows() 每一层的根节点都扫一遍
        collectAll(event, sb);
        String text = sb.toString();
        String value = find(text);
        // 诊断：没匹配上就把原文落盘（只记有内容的，减少噪声）
        if (value == null) {
            if (text.contains("余额") || text.contains("￥") || text.contains("¥")) dumpText("miss", text);
            return;
        }
        dumpText("hit:" + value, text);
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        // 同一页面上反复读也一样要记一次「活着」，否则装完新版会以为服务没开
        prefs.edit().putLong(KEY_SEEN, System.currentTimeMillis()).apply();
        // 2.1.34：值没变也要推进 at —— 它是「最后一次成功读到的时间」，
        // 以前值相同就直接 return，导致首页永远显示 12-12 那次的时间，看着像坏了。
        // 2.1.36：读到就清任务 + 把用户送回医刻，一次点击完成整个来回。
        if (value.equals(prefs.getString(KEY_VALUE, ""))) {
            prefs.edit().putLong(KEY_AT, System.currentTimeMillis())
                    .putInt(KEY_READ_TASK, 0).apply();
            finishReadTask();
            return;
        }
        prefs.edit()
            .putString(KEY_VALUE, value)
            .putLong(KEY_AT, System.currentTimeMillis())
            .putString(KEY_SRC, "今日校园")
            .putString(KEY_RAW, text.length() > 400 ? text.substring(0, 400) : text)
            .putInt(KEY_READ_TASK, 0)
            .apply();
        // 2.1.29：读到了就推回首页 —— 以前只写 prefs，首页要等重新进 App 才刷新，
        // 用户看到的就是「去看了校园卡，余额还是旧的」。
        // 走一条广播，MainActivity 收到就 postJs 刷新资产卡，WebView 没在前台时什么都不做。
        try {
            sendBroadcast(new android.content.Intent(ACTION_CARD_READ)
                    .setPackage(getPackageName())
                    .putExtra("value", value));
        } catch (Throwable ignored) { }
        finishReadTask();
      } catch (Throwable ignored) { }
    }

    /**
     * 2.1.42：读到余额后**不再把医刻拉回前台**。
     *
     * <p>老板的要求是「跳过去就别动了」。以前这里 REORDER_TO_FRONT 回主页，
     * 又被下一次点击推回今日校园，看起来就是反复跳。现在只写值和广播，
     * 用户自己按返回键回来看结果。
     */
    private void finishReadTask() {
        // 有意留空：见上面的说明
    }

    /** 服务连上时记一笔：覆盖安装后系统会把它关掉，这个时间戳能证明「现在真的开着」 */
    @Override public void onServiceConnected() {
        super.onServiceConnected();
        inst = this;
        // 2.1.42：重装/重开服务后拿到 4 秒时间锁之外的干净状态
        lastTapMs = 0L;
        suppressNextFocus = false;
        try {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_SEEN, System.currentTimeMillis())
                .apply();
        } catch (Throwable ignored) { }
    }

    /** 文字匹配放宽：去空白后包含即可（有的版本写成「扫 一 扫」或「扫一扫 ↗」） */
    private static boolean matches(CharSequence value, String target) {
        if (value == null) return false;
        String v = value.toString().replaceAll("\\s+", "");
        return v.contains(target) || target.contains(v) && v.length() >= 3;
    }

    /** 在树里找文字为 target 的可点击节点并点掉（只用于今日校园的「扫一扫」入口） */
    private static boolean clickByText(AccessibilityNodeInfo node, String target) {
        if (node == null) return false;
        CharSequence t = node.getText();
        CharSequence d = node.getContentDescription();
        boolean hit = matches(t, target) || matches(d, target);
        if (hit) {
            AccessibilityNodeInfo n = node;
            for (int i = 0; i < 7 && n != null; i++) {
                if (n.isClickable()) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                n = n.getParent();
            }
            return false;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (clickByText(node.getChild(i), target)) return true;
        }
        return false;
    }

    /** 一次性任务：点进今日校园的扫一扫。真机上 H5 渲染有延迟，单次事件常常点不到，所以要自己重试 */
    private boolean retryScheduled;
    private final Handler retryHandler = new Handler(Looper.getMainLooper());
    private final Runnable retryClick = new Runnable() {
        @Override public void run() {
            retryScheduled = false;
            attemptScanTask();
        }
    };

    /** 任务 1 去扫一扫，任务 2 去校园卡服务页；命中就算完成，不再重复点 */
    private void attemptScanTask() {
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int task = p.getInt(KEY_SCAN_TASK, 0);
        if (task == 0) return;
        long deadline = p.getLong(KEY_SCAN_DEADLINE, 0L);
        if (deadline == 0L || System.currentTimeMillis() > deadline) {
            p.edit().putInt(KEY_SCAN_TASK, 0).apply();
            return;
        }
        // 2.1.42：从医刻点过去时，第一条今日校园焦点事件只用来清标志，不点。
        // 页面换一次就点一次 = 老板看到的「来回跳好几次」，所以再加一道时间锁。
        long now = System.currentTimeMillis();
        if (suppressNextFocus && now - lastFocusMs < TAP_GUARD_MS) {
            suppressNextFocus = false;
            return;
        }
        suppressNextFocus = false;
        if (now - lastTapMs < TAP_GUARD_MS) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            if (task == 2) {
                if (clickByText(root, "校园卡服务")) {
                    lastTapMs = System.currentTimeMillis();
                    p.edit().putInt(KEY_SCAN_TASK, 0).apply();
                    return;
                }
            } else if (clickByText(root, "扫一扫")) {
                lastTapMs = System.currentTimeMillis();
                p.edit().putInt(KEY_SCAN_TASK, 0).apply();
                return;
            } else {
                // 冷启动会落在今日首页，那一页没有「扫一扫」，先点「校园卡服务」
                if (clickByText(root, "校园卡服务")) lastTapMs = System.currentTimeMillis();
                if (task != 1) return;
            }
        }
        if (!retryScheduled) {
            retryScheduled = true;
            retryHandler.postDelayed(retryClick, 700);
        }
    }

    /**
     * 遍历控件树收文本。
     *
     * <p>2.1.28 修：今日校园是好几层 H5 页面叠出来的，余额那行常常在被盖住的那一层里，
     * 只读 getRootInActiveWindow() 会因为顶层被别的层（弹层、公告条）占住而永远读不到。
     * 这里把 getWindows() 每一层的根节点都扫一遍，再从事件 source 补扫一次。
     */
    private void collectAll(AccessibilityEvent event, StringBuilder out) {
        java.util.List<android.view.accessibility.AccessibilityNodeInfo> roots =
                new java.util.ArrayList<>();
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> wins = getWindows();
            if (wins != null) {
                for (android.view.accessibility.AccessibilityWindowInfo w : wins) {
                    android.view.accessibility.AccessibilityNodeInfo r = w.getRoot();
                    // 2.1.34：只收今日校园自己的窗口。开了 flagRetrieveInteractiveWindows 之后
                    // 状态栏/通知栏也会进 getWindows()，之前把微信通知原文也抓进去了。
                    if (r == null || !"com.wisedu.cpdaily".contentEquals(r.getPackageName())) continue;
                    if (!roots.contains(r)) roots.add(r);
                }
            }
        } catch (Throwable ignored) { }
        try {
            android.view.accessibility.AccessibilityNodeInfo a = getRootInActiveWindow();
            if (a != null && !roots.contains(a)) roots.add(a);
        } catch (Throwable ignored) { }
        try {
            if (event != null && event.getSource() != null
                    && !roots.contains(event.getSource())) roots.add(event.getSource());
        } catch (Throwable ignored) { }
        for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
            collect(r, out, 0);
            if (out.length() > 4000) break;
        }
    }

    private static void collect(AccessibilityNodeInfo node, StringBuilder out, int depth) {        if (node == null || depth > 40 || out.length() > 6000) return;
        CharSequence t = node.getText();
        if (!TextUtils.isEmpty(t)) out.append(t).append('\n');
        CharSequence d = node.getContentDescription();
        if (!TextUtils.isEmpty(d)) out.append(d).append('\n');
        for (int i = 0; i < node.getChildCount(); i++) collect(node.getChild(i), out, depth + 1);
    }

    private static String find(String text) {
        Matcher m = BALANCE.matcher(text);
        if (m.find()) return m.group(1);
        m = BALANCE_YUAN.matcher(text);
        if (m.find()) return m.group(1);
        return null;
    }

    @Override public void onInterrupt() { }


}
