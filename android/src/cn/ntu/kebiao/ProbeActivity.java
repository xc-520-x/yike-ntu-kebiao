package cn.ntu.kebiao;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * openid 抓取器：在医刻自己的 WebView 里打开校园卡 H5，
 * 用 shouldInterceptRequest 把每一次请求的 URL 记下来，里面必然带 openid。
 *
 * <p>为什么不用无障碍 + 今日校园：今日校园的校园卡是 WebView，页面文本里根本没有 openid，
 * URL 只存在于网络请求层，无障碍树看不见。
 *
 * <p>Cookie 直接借 CookieManager —— 医刻和今日校园都在系统 WebView 里，
 * 今日校园已经把 card.ntu.edu.cn 的会话 cookie 写进去了。
 */
public class ProbeActivity extends Activity {
    static ProbeActivity cur;

    private TextView log;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final StringBuilder sb = new StringBuilder();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        cur = this;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(28, 48, 28, 28);

        TextView title = new TextView(this);
        title.setText("校园卡 openid 抓取");
        title.setTextSize(21);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setTextSize(13);
        hint.setPadding(0, 12, 0, 12);
        hint.setText("点下面按钮 → 页面加载完点「抓」→ 抓到会自动绑定并显示余额");
        root.addView(hint);

        Button open = new Button(this);
        open.setText("1. 打开校园卡页面");
        open.setAllCaps(false);
        open.setOnClickListener(v -> openCard());
        root.addView(open);

        Button grab = new Button(this);
        grab.setText("2. 抓（页面加载完再点）");
        grab.setAllCaps(false);
        grab.setOnClickListener(v -> grab());
        root.addView(grab);

        log = new TextView(this);
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(log);
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        append("已就绪");
    }

    private void append(String s) {
        sb.append(s).append('\n');
        if (sb.length() > 4000) sb.delete(0, sb.length() - 4000);
        log.setText(sb.toString());
    }

    private void openCard() {
        Class<?> c = null;
        try {
            c = Class.forName("cn.ntu.kebiao.CardSniff");
        } catch (Throwable ignored) { }
        if (c == null) { append("CardSniff 没编译进来"); return; }
        startActivity(new Intent(this, c));
        append("已打开校园卡页面");
    }

    private void grab() {
        try {
            Class<?> c = Class.forName("cn.ntu.kebiao.CardSniff");
            @SuppressWarnings("unchecked")
            java.lang.reflect.Method m = c.getMethod("harvest");
            Object o = m.invoke(null, this);
            append("=== 抓取结果 ===\n" + o);
        } catch (Throwable t) {
            append("抓取出错：" + t);
        }
    }
}
