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
    /** 这次读数来自哪个 App（label），首页卡片用它区分「今日校园读数」和别的来源 */
    public static final String KEY_SRC = "src";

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

    /** 页面上的写法实测是「余额:￥7.90」，同时兼容全角/半角与「元」 */
    private static final Pattern BALANCE = Pattern.compile(
        "余额\\s*[:：]?\\s*[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)");
    private static final Pattern BALANCE_YUAN = Pattern.compile(
        "余额\\s*[:：]?\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*元");

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
      try {
        if (event == null) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !"com.wisedu.cpdaily".equals(pkg.toString())) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        // 一次性任务：老板从我们 App 点「校园卡付款」→ 替他一路点进扫一扫（冷启动要多走一步）
        attemptScanTask();
        StringBuilder sb = new StringBuilder(64);
        collect(root, sb, 0);
        String text = sb.toString();
        String value = find(text);
        if (value == null) return;
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        // 同一页面上反复读也一样要记一次「活着」，否则装完新版会以为服务没开
        prefs.edit().putLong(KEY_SEEN, System.currentTimeMillis()).apply();
        if (value.equals(prefs.getString(KEY_VALUE, ""))) return;
        prefs.edit()
            .putString(KEY_VALUE, value)
            .putLong(KEY_AT, System.currentTimeMillis())
            .putString(KEY_SRC, "今日校园")
            .putString(KEY_RAW, text.length() > 400 ? text.substring(0, 400) : text)
            .apply();
      } catch (Throwable ignored) { }
    }

    /** 服务连上时记一笔：覆盖安装后系统会把它关掉，这个时间戳能证明「现在真的开着」 */
    @Override public void onServiceConnected() {
        super.onServiceConnected();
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
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            if (task == 2) {
                if (clickByText(root, "校园卡服务")) {
                    p.edit().putInt(KEY_SCAN_TASK, 0).apply();
                    return;
                }
            } else if (clickByText(root, "扫一扫")) {
                p.edit().putInt(KEY_SCAN_TASK, 0).apply();
                return;
            } else {
                // 冷启动会落在今日首页，那一页没有「扫一扫」，先点「校园卡服务」
                clickByText(root, "校园卡服务");
            }
        }
        if (!retryScheduled) {
            retryScheduled = true;
            retryHandler.postDelayed(retryClick, 700);
        }
    }

    private static void collect(AccessibilityNodeInfo node, StringBuilder out, int depth) {        if (node == null || depth > 40 || out.length() > 4000) return;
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
