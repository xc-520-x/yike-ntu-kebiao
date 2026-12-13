package cn.ntu.kebiao.life;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 校园卡：只要一个 openid，就能查余额和扫码付款。
 *
 * 为什么不要学工号 / 证件号 / 手机号 / 卡密码：
 *   绑定是「今日校园」里已经做完的事。POST /bind/wechatBind 只在第一次绑卡时用，
 *   同一个 openid 直接调 /home/queryUserMessage 就能拿余额。所以本应用一个字段都不收。
 *
 * 只做「我扫商户码」（主扫）：POST /scan/scanningConsume {openid, qrcode, paytime}，免密码。
 * 不做「商户扫我」的付款码，也不用生成任何码。
 */
public final class EcardActivity extends Activity {

    private static final int INK = 0xFF1A2535;
    private static final int MUTED = 0xFF8A93A3;
    private static final int ACCENT = 0xFF174B8E;
    private static final int GOOD = 0xFF1E8E5A;
    private static final int DANGER = 0xFFC0392B;
    private static final int REQ_SCAN = 7;

    private EcardStore store;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout root;
    private LinearLayout content;
    private TextView status;
    private boolean busy;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new EcardStore(this);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF4F6F9);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(10));
        bar.setBackgroundColor(Color.WHITE);
        Button back = new Button(this);
        back.setText("返回");
        back.setAllCaps(false);
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        TextView title = new TextView(this);
        title.setText("校园卡");
        title.setTextSize(20);
        title.setTextColor(INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button refresh = new Button(this);
        refresh.setText("刷新");
        refresh.setAllCaps(false);
        refresh.setOnClickListener(v -> { if (store.bound()) refreshBalance(true); else render(); });
        bar.addView(refresh);
        root.addView(bar);

        status = new TextView(this);
        status.setTextSize(13);
        status.setTextColor(ACCENT);
        status.setPadding(dp(14), dp(4), dp(14), dp(8));
        root.addView(status);

        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), 0, dp(14), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        render();
        if (store.bound()) refreshBalance(false);

        if (state == null && getIntent() != null && getIntent().getBooleanExtra("scanNow", false) && store.bound()) {
            root.post(() -> startActivityForResult(new Intent(this, ScannerActivity.class), REQ_SCAN));
        }
    }

    // ─────────────────────────────── 界面

    private void render() {
        content.removeAllViews();
        if (!store.bound()) renderSetup(); else renderHome();
    }

    /** 只收一个 openid；可以粘贴今日校园里复制的整条链接，自动抠出来 */
    private void renderSetup() {
        LinearLayout intro = card();
        intro.addView(text("连上今日校园的校园卡", 19, INK, true));
        intro.addView(hint("校园卡绑定在今日校园里已经做过了。这里只要那一个标识（openid），不填学号、不填证件号、不填手机号、不填卡密码。"));
        content.addView(intro);

        LinearLayout box = card();
        box.addView(label("openid"));
        EditText input = new EditText(this);
        input.setHint("粘贴今日校园复制的链接，或直接填 openid");
        input.setTextSize(15);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(false);
        box.addView(input);
        box.addView(hint("今日校园 → 校园卡 → 右上角「…」→ 复制链接，整条粘进来即可。"));
        content.addView(box);

        Button save = new Button(this);
        save.setText("保存并查余额");
        save.setAllCaps(false);
        save.setBackgroundColor(ACCENT);
        save.setTextColor(Color.WHITE);
        content.addView(save, new LinearLayout.LayoutParams(-1, dp(50)));
        save.setOnClickListener(v -> {
            String openid = extractOpenid(input.getText().toString());
            if (openid.isEmpty()) {
                status.setText("没找到 openid。把今日校园里复制的整条链接粘进来，或者只填那串标识。");
                return;
            }
            store.setOpenid(openid);
            status.setText("已保存，正在查余额…");
            render();
            refreshBalance(true);
        });

        content.addView(hint("本机只保存 openid、会话 Cookie 和余额缓存，全部用系统密钥库加密。"));
    }

    private void renderHome() {
        double bal = store.balance();
        LinearLayout head = card();
        head.addView(text(store.name().isEmpty() ? "校园卡" : store.name(), 17, INK, true));
        TextView amount = text(Double.isNaN(bal) ? "——" : "¥" + String.format(java.util.Locale.CHINA, "%.2f", bal), 34, INK, true);
        amount.setPadding(0, dp(8), 0, dp(2));
        head.addView(amount);
        String when = store.balanceAt() > 0 ? "更新于 " + time(store.balanceAt()) : "点「刷新」查余额";
        head.addView(hint(store.cardNo().isEmpty() ? when : "卡号 " + store.cardNo() + " · " + when));
        content.addView(head);

        Button scan = new Button(this);
        scan.setText("扫一扫付款（食堂 / 超市）");
        scan.setAllCaps(false);
        scan.setBackgroundColor(ACCENT);
        scan.setTextColor(Color.WHITE);
        content.addView(scan, new LinearLayout.LayoutParams(-1, dp(52)));
        scan.setOnClickListener(v -> startActivityForResult(new Intent(this, ScannerActivity.class), REQ_SCAN));

        Button unbind = new Button(this);
        unbind.setText("清除本机校园卡信息");
        unbind.setAllCaps(false);
        content.addView(unbind, new LinearLayout.LayoutParams(-1, dp(44)));
        unbind.setOnClickListener(v -> new AlertDialog.Builder(this)
            .setTitle("清除")
            .setMessage("会删掉本机保存的 openid、会话和余额缓存，今日校园里的绑定不受影响。")
            .setPositiveButton("清除", (d, w) -> { store.clear(); status.setText("已清除。"); render(); })
            .setNegativeButton("取消", null)
            .show());

        content.addView(hint("扣款由学校一卡通中心完成，免密码，受单笔限额约束。"));
    }

    // ─────────────────────────────── 行为

    private void refreshBalance(boolean announce) {
        if (busy || !store.bound()) return;
        busy = true;
        if (announce) status.setText("正在查询余额…");
        new Thread(() -> {
            JSONObject r = EcardApi.queryUserMessage(store.openid(), store.cookie());
            String cookie = r.optString("_cookie", store.cookie());
            double bal = EcardApi.findBalance(r);
            String name = deepString(r, "username", "name", "custname");
            String cardNo = deepString(r, "idserial", "cardno", "cardnum");
            String acc = deepString(r, "accstatus", "status");
            ui.post(() -> {
                busy = false;
                if (cookie != null && !cookie.isEmpty()) store.setCookie(cookie);
                if (Double.isNaN(bal)) {
                    String m = r.optString("message", "");
                    status.setText(("查不到余额：" + (m.isEmpty() ? "返回里没有余额字段，openid 可能不对或今日校园里没绑卡" : m)));
                } else {
                    store.saveBalance(bal);
                    store.saveProfile(name, cardNo, acc);
                    status.setText(announce ? "余额已更新" : "");
                }
                render();
            });
        }, "ecard-balance").start();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQ_SCAN || result != RESULT_OK || data == null) return;
        String payload = data.getStringExtra("payload");
        if (payload == null || payload.trim().isEmpty()) return;
        final String qr = payload.trim();
        status.setTextColor(ACCENT);
        status.setText("正在扣款…");
        new Thread(() -> {
            JSONObject r = EcardApi.scanConsume(qr, store.openid(), store.cookie());
            final boolean ok = r.optBoolean("success", false);
            final String msg = r.optString("message", "");
            JSONObject d = r.optJSONObject("resultData");
            final String type = d == null ? "" : d.optString("type", "");
            final String txamt = d == null ? "" : d.optString("txamt", "");
            final String journo = d == null ? "" : d.optString("journo", "");
            ui.post(() -> {
                if (ok && "openeticket".equals(type)) {
                    status.setTextColor(GOOD);
                    status.setText("已领取电子券。");
                } else if (ok) {
                    double yuan = 0;
                    try { yuan = Double.parseDouble(txamt) / 100.0; } catch (Exception ignored) { }
                    status.setTextColor(GOOD);
                    status.setText("支付成功" + (yuan > 0
                        ? " ¥" + String.format(java.util.Locale.CHINA, "%.2f", yuan) : "")
                        + (journo.isEmpty() ? "" : " · 流水 " + journo));
                } else if ("scj".equals(type)) {
                    status.setTextColor(DANGER);
                    status.setText("这是签到码，不是消费码：" + (msg.isEmpty() ? "请扫商户收款码" : msg));
                } else {
                    status.setTextColor(DANGER);
                    status.setText("支付失败：" + (msg.isEmpty() ? "学校没有返回原因" : msg));
                }
                refreshBalance(false);
            });
        }, "ecard-scan").start();
    }

    // ─────────────────────────────── 小工具

    /** 从整条链接里抠 openid；没有链接就当成纯 openid */
    static String extractOpenid(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        Matcher m = Pattern.compile("openid=([A-Za-z0-9]{8,64})").matcher(s);
        if (m.find()) return m.group(1);
        if (Pattern.matches("[A-Za-z0-9]{8,64}", s)) return s;
        return "";
    }

    private static String deepString(JSONObject o, String... keys) {
        if (o == null) return "";
        JSONObject data = o.optJSONObject("resultData");
        for (String k : keys) {
            String v = o.optString(k, "");
            if (!v.isEmpty()) return v;
            if (data != null) {
                v = data.optString(k, "");
                if (!v.isEmpty()) return v;
            }
        }
        return "";
    }

    private static String time(long at) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA);
        return f.format(new java.util.Date(at));
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setLineSpacing(dp(3), 1f);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private TextView hint(String s) {
        TextView t = text(s, 12, MUTED, false);
        t.setPadding(0, dp(6), 0, 0);
        return t;
    }

    private TextView label(String s) {
        TextView t = text(s, 12, MUTED, false);
        t.setPadding(0, dp(8), 0, dp(2));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(14));
        c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }
}
