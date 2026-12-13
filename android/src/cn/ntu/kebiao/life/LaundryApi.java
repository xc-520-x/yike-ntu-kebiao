package cn.ntu.kebiao.life;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 洗衣剩余时间：直接把生活轻享的订单接口拿过来用。
 *
 * 数据来源（合并自 life-lite）：
 *   POST order/list   page/pageSize/displayTag  → 订单数组
 *   POST order/detail orderId                   → completeTime（预计洗完）/ finishTime（实际完成）
 *
 * 剩余时间 = completeTime - 服务器时间，服务器时间由 ApiClient.nowMillis() 校准。
 * 与 LifeActivity.showLaundryProgress 用的是同一套解析，不另写一份逻辑。
 */
public final class LaundryApi {

    private LaundryApi() { }

    /** 同步调用 ApiClient（桥接线程等待，回调走主线程） */
    private static JSONObject callSync(ApiClient api, String path, java.util.Map<String, String> params) {
        final CountDownLatch latch = new CountDownLatch(1);
        final JSONObject[] out = new JSONObject[1];
        final String[] err = new String[1];
        api.post(path, params, (response, error) -> {
            out[0] = response;
            err[0] = error;
            latch.countDown();
        });
        try {
            if (!latch.await(12, TimeUnit.SECONDS)) return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        if (out[0] == null && err[0] != null && !err[0].isEmpty()) return null;
        return out[0];
    }

    private static JSONArray listOf(JSONObject response) {
        if (response == null) return null;
        Object data = response.opt("data");
        if (data instanceof JSONArray) return (JSONArray) data;
        if (data instanceof JSONObject) {
            JSONObject obj = (JSONObject) data;
            for (String key : new String[]{"items", "records", "list"}) {
                JSONArray a = obj.optJSONArray(key);
                if (a != null) return a;
            }
        }
        return null;
    }

    /**
     * 返回 {"ok":true,"left":分钟,"name":"设备名"} 或 {"ok":false,"error":"..."}
     * left 为 0 表示已完成或已到预计结束时间。
     */
    public static JSONObject remaining(Context ctx) {
        JSONObject result = new JSONObject();
        ApiClient api = null;
        try {
            SessionStore session = new SessionStore(ctx);
            if (session.token() == null || session.token().isEmpty()) {
                result.put("ok", false);
                result.put("error", "NO_LOGIN");
                return result;
            }
            api = new ApiClient(ctx, session);
            JSONArray list = listOf(callSync(api, "order/list",
                    ApiClient.form("page", "1", "pageSize", "5", "displayTag", "0")));
            if (list == null || list.length() == 0) {
                result.put("ok", true);
                result.put("left", 0);
                result.put("name", "");
                return result;
            }
            long now = api.nowMillis();
            // 列表里可能没有 completeTime，需要逐个查详情；最多看 3 条，避免卡顿
            for (int i = 0; i < Math.min(3, list.length()); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id", item.optString("orderId", ""));
                JSONObject detail = item;
                if (!id.isEmpty()) {
                    JSONObject resp = callSync(api, "order/detail", ApiClient.form("orderId", id));
                    JSONObject d = resp == null ? null : resp.optJSONObject("data");
                    if (d != null) detail = d;
                }
                String finish = detail.optString("finishTime", "");
                String complete = detail.optString("completeTime", "");
                if (LaundryTiming.finished(finish, now)) continue;   // 已完成，看下一单
                long end = LaundryTiming.parse(complete);
                if (end < 0) continue;                                // 没有预计时间，看下一单
                long remain = LaundryTiming.remaining(end, now);
                result.put("ok", true);
                result.put("left", Math.max(0, Math.round(remain / 60000.0)));
                result.put("name", detail.optString("machineName",
                        detail.optString("goodsName", detail.optString("name", ""))));
                return result;
            }
            result.put("ok", true);
            result.put("left", 0);
            result.put("name", "");
            return result;
        } catch (Throwable t) {
            try {
                result.put("ok", false);
                result.put("error", t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
            } catch (Exception ignored) { }
            return result;
        } finally {
            if (api != null) try { api.close(); } catch (Throwable ignored) { }
        }
    }
}