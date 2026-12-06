package cn.allagan.ocs;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 串流会话上报：手机开始/暂停/结束串流时通知服务器，让管理页与 PC 看到「谁在连、什么模式、什么画质」。
 *
 * <p>语义（0.1.41 起）：</p>
 * <ul>
 *   <li>每次串流生成一个 {@code session_id}；只有同一个 id 的 stop/pause 才会生效，
 *       避免上一次会话迟到的 stop 把新会话清掉（断线重连时最容易发生）；</li>
 *   <li>串流期间每 60 秒发 {@code keepalive}（不再用 start 续命，避免每秒都重写 started 时间）；</li>
 *   <li>keepalive 连续失败 3 次 → 主动发 {@code pause}，别让管理页一直显示"在串流"；</li>
 *   <li>critical 上报（start/stop/pause）失败会重试 2 次（500ms / 1500ms 退避）。</li>
 * </ul>
 */
public final class OcsSession {

    private static final String PREFS = "ocs_session";
    private static final String KEY_CODE = "code";
    private static final String KEY_MODE = "mode";

    private static final int MAX_RETRY = 2;
    private static final int KEEPALIVE_MS = 60_000;
    private static final int PAUSE_AFTER_FAILS = 3;

    private static Handler sKeepAlive;
    private static Runnable sKeepAliveTask;
    private static String sSid;
    private static int sKeepAliveFails;

    private OcsSession() { }

    public static void remember(Context ctx, String code, String mode) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_CODE, code).putString(KEY_MODE, mode).apply();
    }

    private static String newSid() {
        // 8 位够了：一台机器同时只有一条会话，服务端还会按时间窗过滤
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static String sessionBody(Context ctx, String action) {
        String code = code(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"code\":\"").append(code).append("\",\"action\":\"").append(action).append('"');
        if (sSid != null) sb.append(",\"session_id\":\"").append(sSid).append('"');
        sb.append('}');
        return sb.toString();
    }

    /** 开始串流：新会话 id + 首次上报 + 60 秒 keepalive。 */
    public static void reportStart(final Context ctx, final int width, final int height,
                                   final int fps, final double bitrateMbps) {
        final String code = code(ctx);
        if (code.isEmpty()) return;
        final String mode = mode(ctx);
        sSid = newSid();
        sKeepAliveFails = 0;

        String body = "{\"code\":\"" + code + "\",\"action\":\"start\",\"mode\":\"" + mode + "\""
                + ",\"session_id\":\"" + sSid + "\""
                + ",\"width\":" + width + ",\"height\":" + height
                + ",\"fps\":" + fps + ",\"bitrate_mbps\":" + String.format(java.util.Locale.US, "%.1f", bitrateMbps) + "}";
        post(ctx, body, true);

        try {
            stopKeepAlive();
            sKeepAlive = new Handler(Looper.getMainLooper());
            sKeepAliveTask = new Runnable() {
                @Override public void run() {
                    if (sSid == null) return;
                    String ka = "{\"code\":\"" + code + "\",\"action\":\"keepalive\",\"mode\":\"" + mode + "\""
                            + ",\"session_id\":\"" + sSid + "\""
                            + ",\"width\":" + width + ",\"height\":" + height
                            + ",\"fps\":" + fps + ",\"bitrate_mbps\":" + String.format(java.util.Locale.US, "%.1f", bitrateMbps) + "}";
                    post(ctx, ka, false);
                    if (sKeepAlive != null) sKeepAlive.postDelayed(this, KEEPALIVE_MS);
                }
            };
            sKeepAlive.postDelayed(sKeepAliveTask, KEEPALIVE_MS);
        } catch (Throwable ignored) { }
    }

    /** 暂停（息屏/切后台/断网）：保留模式和会话 id，但标记不在串流。 */
    public static void reportPause(Context ctx) {
        if (sSid == null) return;
        OcsDebug.event("SESSION", "pause · sid=" + sSid);
        post(ctx, sessionBody(ctx, "pause"), true);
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
        if (code(ctx).isEmpty()) { sSid = null; return; }
        post(ctx, sessionBody(ctx, "stop"), true);
        sSid = null;
        sKeepAliveFails = 0;
    }

    /** 删卡：让服务端解绑这个用户码（一码一机，不保留旧机记录）。 */
    public static void reportUnbind(Context ctx, String code) {
        if (code == null || code.trim().isEmpty()) return;
        String body = "{\"code\":\"" + code.trim().toUpperCase() + "\",\"action\":\"unbind\"}";
        OcsDebug.event("SESSION", "unbind · " + code);
        post(ctx, body, true);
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
        String c = code(ctx);
        if (c.isEmpty()) return "没有记住用户码（先在设备页点一次连接）";
        String mode = mode(ctx);
        String sid = sSid != null ? sSid : newSid();
        String body = "{\"code\":\"" + c + "\",\"action\":\"start\",\"mode\":\"" + mode + "\""
                + ",\"session_id\":\"" + sid + "\""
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

    /**
     * 发一次上报；critical=true 时失败重试（start/stop/pause/unbind 不能丢）。
     * 全部失败只记日志，绝不抛给调用方。
     */
    private static void post(final Context ctx, final String body, final boolean critical) {
        new Thread(() -> {
            int attempts = critical ? MAX_RETRY + 1 : 1;
            for (int i = 1; i <= attempts; i++) {
                long t0 = System.currentTimeMillis();
                HttpURLConnection conn = null;
                try {
                    String base = baseUrl(ctx);
                    if (base == null) {
                        OcsDebug.event("SESSION", "跳过上报：没有地址服务");
                        return;
                    }
                    String url = base + "/api/session";
                    conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(4000);
                    conn.setReadTimeout(4000);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json");
                    try (OutputStream out = conn.getOutputStream()) {
                        out.write(body.getBytes(StandardCharsets.UTF_8));
                    }
                    int rc = conn.getResponseCode();
                    OcsDebug.event("SESSION", "POST " + url + " HTTP " + rc
                            + (i > 1 ? "（第 " + i + " 次）" : "")
                            + " · " + (System.currentTimeMillis() - t0) + "ms · " + body);
                    if (rc >= 200 && rc < 300) {
                        sKeepAliveFails = 0;
                        return;
                    }
                    if (rc == 429 || rc == 403) return;   // 限流/封禁：重试也没用
                } catch (Exception e) {
                    OcsDebug.event("SESSION", "POST 失败（第 " + i + " 次）· "
                            + (System.currentTimeMillis() - t0) + "ms · " + body, e);
                } finally {
                    if (conn != null) conn.disconnect();
                }
                if (i < attempts) {
                    try { Thread.sleep(i == 1 ? 500L : 1500L); } catch (InterruptedException ignored) { return; }
                }
            }
            // 全是 keepalive 失败 → 主动 pause，别让管理页一直显示在串流
            if (body.contains("\"action\":\"keepalive\"") && sSid != null) {
                sKeepAliveFails++;
                if (sKeepAliveFails >= PAUSE_AFTER_FAILS) {
                    OcsDebug.event("SESSION", "keepalive 连续失败 " + sKeepAliveFails + " 次 → 上报 pause");
                    post(ctx, sessionBody(ctx, "pause"), false);
                }
            }
        }).start();
    }
}
