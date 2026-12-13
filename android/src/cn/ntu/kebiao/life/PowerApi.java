package cn.ntu.kebiao.life;

import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;

/**
 * 南通大学在线缴费平台（pay.ntu.edu.cn）宿舍电量查询。
 *
 * 接口全部为实测所得（2026-12-09，启秀校区 5号楼）：
 *   POST /querybuildingList  eletype=4&factorycode=E017&sign=qixiu
 *        → {"buildinglist":[{"buildingid":"14","buildingname":"5号楼"}],"returncode":"SUCCESS"}
 *   POST /queryRoomList      buildingid=14&schoolid=4&factorycode=E017&sign=qixiu
 *        → {"roomlist":[{"roomid":"5221","roomname":"5101"}],"returncode":"SUCCESS"}
 *   POST /querySydl          room_id=5221&loudong_id=14&xiaoqu_id=4&factorycode=E017&sign=qixiu
 *        → {"balance":59.120117,"returncode":"SUCCESS","returnmsg":"ok"}
 *
 * 鉴权完全依赖 WebView 里登录后的 Cookie（CookieManager 可读 httpOnly），
 * 本类不接触、不存储任何密码。
 */
public final class PowerApi {
    static final String HOST = "https://pay.ntu.edu.cn";
    static final String PAGE = HOST + "/elecdetails5118E017";
    static final String FACTORY = "E017";
    static final String SIGN = "qixiu";
    /** 缴费项目「学生宿舍电费」的 eletype，实测为 4 */
    static final String ELETYPE = "4";

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private PowerApi() { }

    /** 读取缴费平台登录态；没有就是还没登录 */
    public static String cookie() {
        String c = CookieManager.getInstance().getCookie(HOST);
        return c == null ? "" : c;
    }

    public static boolean loggedIn() {
        String c = cookie();
        return !c.isEmpty() && (c.contains("JSESSIONID") || c.contains("SESSION"));
    }

    /** POST 表单，返回响应文本；失败抛异常由调用方翻成人话 */
    public static String post(String path, String body) throws Exception {
        HttpsURLConnection con = (HttpsURLConnection) new URL(HOST + path).openConnection();
        try {
            con.setRequestMethod("POST");
            con.setConnectTimeout(15000);
            con.setReadTimeout(20000);
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            con.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            con.setRequestProperty("Referer", PAGE);
            con.setRequestProperty("Cookie", cookie());
            con.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36");
            OutputStream os = con.getOutputStream();
            os.write(body.getBytes(UTF8));
            os.close();
            int code = con.getResponseCode();
            InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while (in != null && (n = in.read(buf)) != -1) bos.write(buf, 0, n);
            if (in != null) in.close();
            String text = bos.toString("UTF-8");
            String type = con.getContentType();
            // 实测：未登录时缴费平台的 POST 接口返回 HTTP 200 + 空体（不重定向、不报错），
            // 所以空体就是「没有登录态」，别让它伪装成解析失败。
            if (text.trim().isEmpty()) throw new IllegalStateException("NO_LOGIN");
            if (type != null && type.toLowerCase(java.util.Locale.ROOT).contains("text/html")) {
                throw new IllegalStateException("NO_LOGIN");
            }
            if (code >= 400) throw new IllegalStateException("HTTP_" + code);
            return text;
        } finally {
            con.disconnect();
        }
    }

    private static String enc(String v) {
        try { return URLEncoder.encode(v, "UTF-8"); } catch (Exception e) { return v; }
    }

    /** 楼栋列表 -> [{id,name}] */
    public static JSONArray buildings(int schoolId) throws Exception {
        String body = "eletype=" + enc(ELETYPE) + "&factorycode=" + enc(FACTORY) + "&sign=" + enc(SIGN);
        JSONObject o = new JSONObject(post("/querybuildingList", body));
        JSONArray src = o.optJSONArray("buildinglist");
        JSONArray out = new JSONArray();
        if (src != null) {
            for (int i = 0; i < src.length(); i++) {
                JSONObject b = src.optJSONObject(i);
                if (b == null) continue;
                JSONObject item = new JSONObject();
                item.put("id", b.optString("buildingid", ""));
                item.put("name", b.optString("buildingname", ""));
                out.put(item);
            }
        }
        return out;
    }

    /** 房间列表 -> [{id,name}] */
    public static JSONArray rooms(int schoolId, int buildingId) throws Exception {
        String body = "buildingid=" + buildingId + "&schoolid=" + schoolId
            + "&factorycode=" + enc(FACTORY) + "&sign=" + enc(SIGN);
        JSONObject o = new JSONObject(post("/queryRoomList", body));
        JSONArray src = o.optJSONArray("roomlist");
        JSONArray out = new JSONArray();
        if (src != null) {
            for (int i = 0; i < src.length(); i++) {
                JSONObject r = src.optJSONObject(i);
                if (r == null) continue;
                JSONObject item = new JSONObject();
                item.put("id", r.optString("roomid", ""));
                item.put("name", r.optString("roomname", ""));
                out.put(item);
            }
        }
        return out;
    }

    /** 剩余电量（度） */
    public static double balance(int schoolId, int buildingId, int roomId) throws Exception {
        String body = "room_id=" + roomId + "&loudong_id=" + buildingId
            + "&xiaoqu_id=" + schoolId + "&factorycode=" + enc(FACTORY) + "&sign=" + enc(SIGN);
        JSONObject o = new JSONObject(post("/querySydl", body));
        String rc = o.optString("returncode", "");
        if (!"SUCCESS".equals(rc)) {
            throw new IllegalStateException(o.optString("returnmsg", rc));
        }
        return o.optDouble("balance", Double.NaN);
    }

    /**
     * 默认校区：启秀=4（实测）。其余校区值取自缴费页下拉，运行时由 JS 传进来。
     */
    static final int DEFAULT_SCHOOL = 4;


}
