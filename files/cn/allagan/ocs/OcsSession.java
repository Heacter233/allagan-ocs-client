package cn.allagan.ocs;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.content.SharedPreferences;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 串流会话上报：手机开始/结束串流时各通知服务器一次，
 * 让管理页能看到「谁在连、用什么模式、什么分辨率/帧率/码率」。
 */
public final class OcsSession {

    private static final String PREFS = "ocs_session";
    private static final String KEY_CODE = "code";
    private static final String KEY_MODE = "mode";

    private static Handler sKeepAlive;
    private static Runnable sKeepAliveTask;

    private OcsSession() { }

    public static void remember(Context ctx, String code, String mode) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_CODE, code).putString(KEY_MODE, mode).apply();
    }

    public static void reportStart(final Context ctx, final int width, final int height, final int fps, final double bitrateMbps) {
        final String code = code(ctx);
        if (code.isEmpty()) return;
        final String mode = mode(ctx);
        final String body = "{\"code\":\"" + code + "\",\"action\":\"start\",\"mode\":\"" + mode + "\""
                + ",\"width\":" + width + ",\"height\":" + height
                + ",\"fps\":" + fps + ",\"bitrate_mbps\":" + String.format(java.util.Locale.US, "%.1f", bitrateMbps) + "}";
        post(ctx, body);

        // 串流期间每 60 秒续报一次，服务端据此认定会话仍在进行
        try {
            stopKeepAlive();
            sKeepAlive = new Handler(Looper.getMainLooper());
            sKeepAliveTask = new Runnable() {
                @Override public void run() {
                    post(ctx, body);
                    if (sKeepAlive != null) sKeepAlive.postDelayed(this, 60_000);
                }
            };
            sKeepAlive.postDelayed(sKeepAliveTask, 60_000);
        } catch (Throwable ignored) { }
    }

    private static void stopKeepAlive() {
        try {
            if (sKeepAlive != null && sKeepAliveTask != null) sKeepAlive.removeCallbacks(sKeepAliveTask);
        } catch (Throwable ignored) { }
        sKeepAlive = null;
        sKeepAliveTask = null;
    }

    public static void reportStop(Context ctx) {
        stopKeepAlive();
        final String code = code(ctx);
        if (code.isEmpty()) return;
        post(ctx, "{\"code\":\"" + code + "\",\"action\":\"stop\"}");
    }

    private static String code(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CODE, "");
    }

    private static String mode(Context ctx) {
        String m = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODE, "relay");
        return m == null || m.isEmpty() ? "relay" : m;
    }


    /** 端点可能是 /resolve 或 /announce：统一取 scheme://authority，别把路径拼进去。 */
    private static String baseUrl(Context ctx) {
        String endpoint = Config.resolveEndpoint(ctx);
        if (endpoint == null) return null;
        try {
            java.net.URI u = java.net.URI.create(endpoint.trim());
            if (u.getScheme() != null && u.getAuthority() != null) {
                return u.getScheme() + "://" + u.getAuthority();
            }
        } catch (Exception ignored) {
        }
        return endpoint;
    }


    /** 同步发一次会话上报，返回 "HTTP 200 ok" 之类的可读结果（给诊断按钮用）。 */
    public static String test(Context ctx, int width, int height, int fps, double bitrateMbps) {
        String code = code(ctx);
        if (code.isEmpty()) return "没有记住用户码（先在设备页点一次连接）";
        String mode = mode(ctx);
        String body = "{\"code\":\"" + code + "\",\"action\":\"start\",\"mode\":\"" + mode + "\""
                + ",\"width\":" + width + ",\"height\":" + height
                + ",\"fps\":" + fps + ",\"bitrate_mbps\":" + String.format(java.util.Locale.US, "%.1f", bitrateMbps) + "}";
        try {
            String base = baseUrl(ctx);
            if (base == null) return "没有可用的地址服务";
            HttpURLConnection conn = (HttpURLConnection) new URL(base + "/api/session").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int rc = conn.getResponseCode();
            conn.disconnect();
            OcsDebug.event("SESSION", "test → " + base + "/api/session HTTP " + rc);
            return "HTTP " + rc + "（" + base + "）";
        } catch (Exception e) {
            OcsDebug.event("SESSION", "test 失败", e);
            return "失败：" + e;
        }
    }

    private static void post(final Context ctx, final String body) {
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                String base = baseUrl(ctx);
                if (base == null) {
                    OcsDebug.event("SESSION", "跳过上报：没有地址服务");
                    return;
                }
                String url = base + "/api/session";
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(4000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
                int rc = conn.getResponseCode();
                conn.disconnect();
                OcsDebug.event("SESSION", "POST " + url + " HTTP " + rc + " · "
                        + (System.currentTimeMillis() - t0) + "ms · " + body);
            } catch (Exception e) {
                OcsDebug.event("SESSION", "POST 失败 · " + (System.currentTimeMillis() - t0) + "ms · " + body, e);
            }
        }).start();
    }
}
