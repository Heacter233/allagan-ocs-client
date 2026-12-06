package cn.allagan.ocs;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * 运行期调试记录器（DEBUG 模式）。
 *
 * <p>由用户在 DEBUG 面板里手动开启。开启后把带时间戳的事件写进
 * {@code getFilesDir()/debug/ocs-debug-<时间>.log}，串流结束后可一键导出成文本文件
 * 交给开发者分析（P2P 打洞/链路切换/会话上报都在里面）。</p>
 *
 * <p>三条约束：</p>
 * <ul>
 *   <li>关闭时不写文件、不占内存（所有入口先判断 {@link #recording()}）；</li>
 *   <li>任何异常都不许冒泡到业务代码（记录器不能把 App 弄崩）；</li>
 *   <li>单文件上限 4 MB，超了自动停止并留一行说明，避免吃满存储。</li>
 * </ul>
 */
public final class OcsDebug {

    public static final String TAG = "OcsDebug";

    private static final String PREF = "ocs";
    private static final String KEY_ENABLED = "debug_enabled";
    private static final String KEY_LAST_FILE = "debug_last_file";
    private static final long MAX_BYTES = 4L * 1024L * 1024L;
    private static final int RECENT_MAX = 400;

    private static final Object LOCK = new Object();
    private static final ArrayDeque<String> recent = new ArrayDeque<>();

    private static PrintWriter out;
    private static File file;
    private static long startedAt = 0L;
    private static long written = 0L;
    private static boolean stoppedBySize = false;
    private static Thread.UncaughtExceptionHandler previousHandler;

    private OcsDebug() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 用户是否打开了 DEBUG 开关（开关本身持久化，重启 App 仍生效）。 */
    public static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ENABLED, false);
    }

    /** 当前是否真的在写日志。 */
    public static boolean recording() {
        synchronized (LOCK) {
            return out != null;
        }
    }

    public static void setEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, on).apply();
        if (on) {
            start(ctx, "user");
        } else {
            stop();
        }
    }

    /** 开始一次记录会话（同一时刻只保留一个文件）。 */
    public static void start(Context ctx, String note) {
        synchronized (LOCK) {
            if (out != null) return;
            try {
                File dir = new File(ctx.getFilesDir(), "debug");
                if (!dir.exists() && !dir.mkdirs()) {
                    Log.w(TAG, "调试目录创建失败：" + dir);
                    return;
                }
                String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
                file = new File(dir, "ocs-debug-" + stamp + ".log");
                out = new PrintWriter(new FileOutputStream(file, true), true);
                startedAt = System.currentTimeMillis();
                written = 0L;
                stoppedBySize = false;
                recent.clear();
                prefs(ctx).edit().putString(KEY_LAST_FILE, file.getAbsolutePath()).apply();
                installCrashHandler();
                writeLocked("SESSION", "开始记录（" + note + "）· 文件 " + file.getName());
                writeLocked("ENV", buildEnvironment(ctx));
                Log.i(TAG, "DEBUG 开始：" + file.getAbsolutePath());
            } catch (Throwable t) {
                Log.w(TAG, "启动 DEBUG 记录失败", t);
                out = null;
                file = null;
            }
        }
    }

    /** 停止记录（幂等）。 */
    public static void stop() {
        synchronized (LOCK) {
            if (out == null) return;
            writeLocked("SESSION", "停止记录 · 共 " + written + " 字节");
            try {
                out.flush();
                out.close();
            } catch (Throwable ignored) {
            }
            out = null;
            restoreCrashHandler();
            Log.i(TAG, "DEBUG 停止");
        }
    }

    /** 写一条事件；未开启时开销只有一次 volatile 读。 */
    public static void event(String tag, String msg) {
        synchronized (LOCK) {
            if (out == null) return;
            writeLocked(tag, msg);
        }
    }

    public static void event(String tag, String msg, Throwable t) {
        StringBuilder sb = new StringBuilder(msg == null ? "" : msg);
        if (t != null) {
            sb.append(" | ").append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
        }
        event(tag, sb.toString());
    }

    private static void writeLocked(String tag, String msg) {
        if (out == null) return;
        try {
            long elapsed = startedAt == 0 ? 0 : System.currentTimeMillis() - startedAt;
            String line = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(new Date())
                    + " +" + elapsed + "ms [" + tag + "] " + msg;
            out.println(line);
            written += line.length() + 1;
            recent.addLast(line);
            while (recent.size() > RECENT_MAX) recent.removeFirst();
            if (written > MAX_BYTES && !stoppedBySize) {
                stoppedBySize = true;
                out.println("! 日志超过 4 MB，自动停止记录");
                out.flush();
                out.close();
                out = null;
                restoreCrashHandler();
            }
        } catch (Throwable ignored) {
            // 记录器本身不许影响业务
        }
    }

    private static String buildEnvironment(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("品牌=").append(android.os.Build.BRAND)
                .append(" 型号=").append(android.os.Build.MODEL)
                .append(" SDK=").append(android.os.Build.VERSION.SDK_INT)
                .append(" 版本=").append(appVersion(ctx));
        sb.append(" | P2P模式=").append(Config.describeP2p(Config.p2pMode(ctx)));
        sb.append(" | 端点=").append(Config.describe(ctx));
        sb.append(" | 原生库=").append(EasyTierNative.loaded ? "已加载" : ("未加载：" + EasyTierNative.loadError));
        return sb.toString();
    }

    public static String appVersion(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 最近若干行（给 DEBUG 面板预览用）。 */
    public static String tail(int n) {
        synchronized (LOCK) {
            StringBuilder sb = new StringBuilder();
            int skip = Math.max(0, recent.size() - n);
            int i = 0;
            for (String line : recent) {
                if (i++ < skip) continue;
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    public static String status(Context ctx) {
        synchronized (LOCK) {
            if (out != null) {
                return "记录中 · " + (file == null ? "?" : file.getName()) + " · " + human(written);
            }
            String last = prefs(ctx).getString(KEY_LAST_FILE, "");
            if (last.isEmpty()) return "未记录过";
            File f = new File(last);
            return "已停止 · " + f.getName() + " · " + (f.exists() ? human(f.length()) : "文件已丢失");
        }
    }

    public static String lastFilePath(Context ctx) {
        synchronized (LOCK) {
            if (file != null) return file.getAbsolutePath();
        }
        return prefs(ctx).getString(KEY_LAST_FILE, "");
    }

    /** 把当前日志复制到用户选的位置（SAF Uri）。 */
    public static boolean exportTo(Context ctx, Uri uri) {
        String path = lastFilePath(ctx);
        if (path.isEmpty() || !new File(path).exists()) return false;
        try (OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wt")) {
            if (os == null) return false;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(path), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) {
                    os.write((line + "\n").getBytes("UTF-8"));
                }
            }
            os.flush();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "导出 DEBUG 日志失败", t);
            return false;
        }
    }

    private static void installCrashHandler() {
        try {
            previousHandler = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
                event("CRASH", "线程 " + thread.getName() + " 崩溃：" + Log.getStackTraceString(ex));
                stop();
                if (previousHandler != null) previousHandler.uncaughtException(thread, ex);
            });
        } catch (Throwable ignored) {
        }
    }

    private static void restoreCrashHandler() {
        try {
            if (previousHandler != null) {
                Thread.setDefaultUncaughtExceptionHandler(previousHandler);
                previousHandler = null;
            }
        } catch (Throwable ignored) {
        }
    }

    public static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
