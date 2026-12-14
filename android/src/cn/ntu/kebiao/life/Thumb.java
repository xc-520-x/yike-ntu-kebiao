package cn.ntu.kebiao.life;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 极简网络缩略图加载器：只够附加洗剂那一排商品图用，不引第三方库。
 * 内存 LRU 缓存 + 圆角裁切 + 视图复用时按 tag 校验，避免错位。
 */
final class Thumb {
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(64);
    private static final int TIMEOUT_MS = 8000;

    private Thumb() { }

    static void placeholder(ImageView view, int radiusPx) {
        ColorDrawable bg = new ColorDrawable(0xFFF1F3F5);
        view.setImageDrawable(bg);
        view.setBackground(round(0xFFF1F3F5, radiusPx));
        view.setClipToOutline(true);
    }

    static void load(final ImageView view, final String url, final int sizePx, final int radiusPx) {
        if (view == null) return;
        if (url == null || url.trim().isEmpty()) { placeholder(view, radiusPx); return; }
        final String key = sizePx + "@" + url.trim();
        Bitmap hit = CACHE.get(key);
        if (hit != null) { view.setImageBitmap(hit); view.setBackground(round(0xFFF1F3F5, radiusPx)); return; }
        placeholder(view, radiusPx);
        view.setTag(key);
        new Thread(new Runnable() {
            @Override public void run() {
                Bitmap bmp = null;
                try {
                    HttpURLConnection con = (HttpURLConnection) new URL(url.trim()).openConnection();
                    con.setConnectTimeout(TIMEOUT_MS);
                    con.setReadTimeout(TIMEOUT_MS);
                    con.setInstanceFollowRedirects(true);
                    con.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) YiKe");
                    InputStream in = con.getInputStream();
                    BitmapFactory.Options opt = new BitmapFactory.Options();
                    opt.inJustDecodeBounds = true;
                    byte[] raw = readAll(in);
                    if (raw != null) {
                        BitmapFactory.decodeByteArray(raw, 0, raw.length, opt);
                        opt.inJustDecodeBounds = false;
                        opt.inSampleSize = sample(opt.outWidth, opt.outHeight, sizePx);
                        bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, opt);
                    }
                } catch (Throwable ignored) { }
                final Bitmap done = bmp == null ? null : round(bmp, radiusPx);
                if (done == null) return;
                CACHE.put(key, done);
                view.post(new Runnable() {
                    @Override public void run() {
                        if (key.equals(String.valueOf(view.getTag()))) {
                            view.setImageBitmap(done);
                            view.setBackground(round(0xFFF1F3F5, radiusPx));
                        }
                    }
                });
            }
        }, "thumb").start();
    }

    private static byte[] readAll(InputStream in) {
        if (in == null) return null;
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return bos.toByteArray();
        } catch (Exception e) { return null; }
    }

    private static int sample(int w, int h, int target) {
        int s = 1;
        if (target <= 0) return s;
        while (w / (s * 2) >= target && h / (s * 2) >= target) s *= 2;
        return s;
    }

    static Bitmap round(Bitmap src, int radiusPx) {
        if (src == null) return null;
        try {
            Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            float r = Math.max(0, radiusPx);
            canvas.drawRoundRect(new RectF(0, 0, src.getWidth(), src.getHeight()), r, r, paint);
            return out;
        } catch (Throwable t) { return src; }
    }

    private static Drawable round(int color, int radiusPx) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(Math.max(0, radiusPx));
        return d;
    }
}
