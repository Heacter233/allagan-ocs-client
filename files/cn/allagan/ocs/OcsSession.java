package cn.allagan.ocs;

import android.content.Context;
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

    private OcsSession() { }

    public static void remember(Context ctx, String code, String mode) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_CODE, code).putString(KEY_MODE, mode).apply();
    }

    public static void reportStart(Context ctx, int width, int height, int fps, double bitrateMbps) {
        final String code = code(ctx);
        if (code.isEmpty()) return;
        final String mode = mode(ctx);
        post(ctx, "{\"code\":\"" + code + "\",\"action\":\"start\",\"mode\":\"" + mode + "\""
                + ",\"width\":" + width + ",\"height\":" + height
                + ",\"fps\":" + fps + ",\"bitrate_mbps\":" + String.format(java.util.Locale.US, "%.1f", bitrateMbps) + "}");
    }

    public static void reportStop(Context ctx) {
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


    /** 同步发一次会话上报，返回 "HTTP 200 ok" 之类的可读结果（给诊断按钮用）。 */
    public static String test(Context ctx, int width, int height, int fps, double bitrateMbps) {
        String code = code(ctx);
        if (code.isEmpty()) return "没有记住用户码（先在设备页点一次连接）";
        String mode = mode(ctx);
        String body = "{\"code\":\"" + code + "\",\"action\":\"start\",\"mode\":\"" + mode + "\""
                + ",\"width\":" + width + ",\"height\":" + height
                + ",\"fps\":" + fps + ",\"bitrate_mbps\":" + String.format(java.util.Locale.US, "%.1f", bitrateMbps) + "}";
        try {
            String endpoint = Config.resolveEndpoint(ctx);
            String base = endpoint.endsWith("/resolve")
                    ? endpoint.substring(0, endpoint.length() - "/resolve".length())
                    : endpoint;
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
            return "HTTP " + rc + "（" + base + "）";
        } catch (Exception e) {
            return "失败：" + e;
        }
    }

    private static void post(final Context ctx, final String body) {
        new Thread(() -> {
            try {
                String endpoint = Config.resolveEndpoint(ctx);
                String base = endpoint.endsWith("/resolve")
                        ? endpoint.substring(0, endpoint.length() - "/resolve".length())
                        : endpoint;
                HttpURLConnection conn = (HttpURLConnection) new URL(base + "/api/session").openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(4000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
                conn.getResponseCode();
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }).start();
    }
}
