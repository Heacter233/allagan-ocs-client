package cn.allagan.ocs;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

/**
 * EasyTier 连接管理入口：静态方法 + 极简状态机，不绑定 {@link EasyTierVpnService}。
 *
 * <p>职责：</p>
 * <ul>
 *   <li>校验原生库是否可加载，不可加载时直接返回错误码；</li>
 *   <li>把网络参数通过 Intent 交给 EasyTierVpnService，并启动前台服务；</li>
 *   <li>维护 IDLE / STARTING / RUNNING / ERROR 状态，并轮询
 *       {@code EasyTierVpnService.lastError} 捕获服务侧失败；</li>
 *   <li>所有异常都在本类内部消化，绝不抛给调用方。</li>
 * </ul>
 *
 * <p>服务侧可选回调：{@link #onServiceStarted()}、{@link #onServiceStopped()}、
 * {@link #onServiceError(String)}。不调用也能工作（启动宽限期后自动进入 RUNNING），
 * 调用则状态更精确。</p>
 *
 * <p>Intent extra 的键见 {@link #EXTRA_NETWORK} 等常量，服务侧可直接引用。</p>
 */
public final class EasyTierManager {

    /** 连接状态。 */
    public enum State {
        /** 未启动或已停止。 */
        IDLE,
        /** 已拉起服务，等待隧道建立。 */
        STARTING,
        /** 隧道已建立。 */
        RUNNING,
        /** 启动失败或服务侧报错，详情见 {@link #lastError()}。 */
        ERROR
    }

    /** start() 成功（含已在运行时的幂等返回）。 */
    public static final int RESULT_OK = 0;
    /** 原生库未加载，无法启动。 */
    public static final int ERROR_NATIVE_NOT_LOADED = -1;
    /** 参数非法（Context 为空、网络名为空等）。 */
    public static final int ERROR_INVALID_ARGUMENT = -2;
    /** 系统拒绝启动前台服务（权限不足、后台限制等）。 */
    public static final int ERROR_SERVICE_START_FAILED = -3;

    /** Intent extra：网络名（必填）。 */
    public static final String EXTRA_NETWORK = "network";
    /** Intent extra：网络密钥。 */
    public static final String EXTRA_SECRET = "secret";
    /** Intent extra：对等节点，逗号分隔。 */
    public static final String EXTRA_PEERS = "peers";
    /** Intent extra：本机虚拟 IPv4。 */
    public static final String EXTRA_IPV4 = "ipv4";

    private static final String TAG = "EasyTierManager";

    /**
     * 服务启动后多久没有报错就认为进入运行态。
     * 没有绑定，只能这样兜底；服务侧调用 {@link #onServiceStarted()} 可立即生效。
     */
    private static final long RUNNING_GRACE_MS = 3000L;

    private static final Object LOCK = new Object();

    private static volatile State state = State.IDLE;
    private static volatile String lastError = "";
    private static volatile long startingAt = 0L;

    /** 已经处理过的服务侧错误文本，避免把上一轮遗留的 lastError 当成新错误。 */
    private static volatile String seenServiceError = null;

    private EasyTierManager() {
    }

    /**
     * 启动 EasyTier。需已调用过 {@code VpnService.prepare()} 并获得用户授权。
     *
     * @return {@link #RESULT_OK} 或负的错误码，错误详情见 {@link #lastError()}
     */
    public static int start(Context ctx, String network, String secret, String peers, String ipv4) {
        try {
            boolean nativeReady;
            String nativeReason = null;
            try {
                nativeReady = EasyTierNative.loaded;
                nativeReason = EasyTierNative.loadError;
            } catch (Throwable t) {
                nativeReady = false;
                nativeReason = "EasyTier 原生库初始化异常：" + describe(t);
            }
            if (!nativeReady) {
                return fail(ERROR_NATIVE_NOT_LOADED,
                        (nativeReason == null || nativeReason.trim().isEmpty())
                                ? "EasyTier 原生库未加载"
                                : nativeReason);
            }
            if (ctx == null) {
                return fail(ERROR_INVALID_ARGUMENT, "Context 为空，无法启动 EasyTier");
            }
            String net = safeTrim(network);
            if (net.isEmpty()) {
                return fail(ERROR_INVALID_ARGUMENT, "网络名不能为空");
            }

            final Context app = applicationContext(ctx);
            synchronized (LOCK) {
                refreshLocked();
                if (state == State.STARTING || state == State.RUNNING) {
                    // 重复调用视为幂等成功，不重复拉起服务。
                    return RESULT_OK;
                }

                Intent intent = new Intent(app, EasyTierVpnService.class);
                intent.putExtra(EXTRA_NETWORK, net);
                intent.putExtra(EXTRA_SECRET, safeTrim(secret));
                intent.putExtra(EXTRA_PEERS, safeTrim(peers));
                intent.putExtra(EXTRA_IPV4, safeTrim(ipv4));

                // 记录启动前的服务错误，避免把上一轮遗留值误判成本轮失败。
                seenServiceError = readServiceError();

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        app.startForegroundService(intent);
                    } else {
                        app.startService(intent);
                    }
                } catch (IllegalStateException e) {
                    return fail(ERROR_SERVICE_START_FAILED,
                            "系统拒绝启动 EasyTier 前台服务（可能需要在可见界面中操作）：" + describe(e));
                } catch (SecurityException e) {
                    return fail(ERROR_SERVICE_START_FAILED,
                            "缺少前台服务或 VPN 相关权限：" + describe(e));
                } catch (Throwable t) {
                    return fail(ERROR_SERVICE_START_FAILED,
                            "启动 EasyTier 服务失败：" + describe(t));
                }

                state = State.STARTING;
                startingAt = SystemClock.elapsedRealtime();
                lastError = "";
                return RESULT_OK;
            }
        } catch (Throwable t) {
            return fail(ERROR_SERVICE_START_FAILED, "启动 EasyTier 失败：" + describe(t));
        }
    }

    /**
     * 停止 EasyTier。无论服务是否存在都会把状态复位为 {@link State#IDLE}。
     */
    public static void stop(Context ctx) {
        try {
            if (ctx != null) {
                Context app = applicationContext(ctx);
                try {
                    app.stopService(new Intent(app, EasyTierVpnService.class));
                } catch (Throwable t) {
                    Log.w(TAG, "停止 EasyTier 服务时发生异常", t);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "停止 EasyTier 失败", t);
        } finally {
            synchronized (LOCK) {
                state = State.IDLE;
                lastError = "";
                seenServiceError = null;
                startingAt = 0L;
            }
        }
    }

    /** 返回当前状态，展示时建议直接用 {@link #statusText()}。 */
    public static State getState() {
        try {
            refreshState();
            return state;
        } catch (Throwable t) {
            Log.w(TAG, "读取 EasyTier 状态失败", t);
            return State.ERROR;
        }
    }

    /**
     * 状态文案：未启动 / 启动中 / 运行中 / 错误：xxx。
     */
    public static String statusText() {
        try {
            refreshState();
            State current = state;
            if (current == State.STARTING) {
                return "启动中";
            }
            if (current == State.RUNNING) {
                return "运行中";
            }
            if (current == State.ERROR) {
                String message = safeTrim(lastError);
                return message.isEmpty() ? "错误：未知错误" : "错误：" + message;
            }
            return "未启动";
        } catch (Throwable t) {
            return "错误：" + describe(t);
        }
    }

    /** 是否已进入运行态（启动中不算）。 */
    public static boolean isRunning() {
        try {
            refreshState();
            return state == State.RUNNING;
        } catch (Throwable t) {
            Log.w(TAG, "判断 EasyTier 运行状态失败", t);
            return false;
        }
    }

    /** 最近一次错误文案，无错误时为空串。 */
    public static String lastError() {
        String message = lastError;
        return message == null ? "" : message;
    }

    /** 原生库是否可用；为 false 时不要展示启动入口。 */
    public static boolean isNativeReady() {
        try {
            return EasyTierNative.loaded;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 供 {@link EasyTierVpnService} 在隧道建立成功后调用（可选）。
     */
    public static void onServiceStarted() {
        try {
            synchronized (LOCK) {
                state = State.RUNNING;
                lastError = "";
                seenServiceError = readServiceError();
            }
        } catch (Throwable t) {
            Log.w(TAG, "处理 EasyTier 启动回调失败", t);
        }
    }

    /**
     * 供 {@link EasyTierVpnService} 在自身销毁时调用（可选）。
     */
    public static void onServiceStopped() {
        try {
            synchronized (LOCK) {
                state = State.IDLE;
                lastError = "";
                seenServiceError = null;
                startingAt = 0L;
            }
        } catch (Throwable t) {
            Log.w(TAG, "处理 EasyTier 停止回调失败", t);
        }
    }

    /**
     * 供 {@link EasyTierVpnService} 在建立隧道失败时调用（可选）。
     *
     * @param message 给用户看的错误说明，可为空
     */
    public static void onServiceError(String message) {
        try {
            synchronized (LOCK) {
                String text = safeTrim(message);
                state = State.ERROR;
                lastError = text.isEmpty() ? "EasyTier 服务报错" : text;
                seenServiceError = readServiceError();
            }
        } catch (Throwable t) {
            Log.w(TAG, "处理 EasyTier 错误回调失败", t);
        }
    }

    /** 只读取状态，不向外抛异常。 */
    private static void refreshState() {
        synchronized (LOCK) {
            try {
                refreshLocked();
            } catch (Throwable t) {
                Log.w(TAG, "刷新 EasyTier 状态失败", t);
            }
        }
    }

    /** 在持有 LOCK 时调用。 */
    private static void refreshLocked() {
        String err = readServiceError();
        if (err == null || err.isEmpty()) {
            seenServiceError = null;
        } else if (!err.equals(seenServiceError)) {
            seenServiceError = err;
            if (state != State.IDLE) {
                state = State.ERROR;
                lastError = err;
                return;
            }
        }

        if (state == State.STARTING
                && SystemClock.elapsedRealtime() - startingAt >= RUNNING_GRACE_MS) {
            state = State.RUNNING;
            lastError = "";
        }
    }

    /** 读取服务侧的静态错误字段；服务未就绪或字段不可读时返回 null。 */
    private static String readServiceError() {
        try {
            return safeTrim(EasyTierVpnService.lastError);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 记录错误并返回错误码；synchronized 可重入，允许在锁内调用。 */
    private static int fail(int code, String message) {
        String text = safeTrim(message);
        if (text.isEmpty()) {
            text = "EasyTier 操作失败";
        }
        synchronized (LOCK) {
            state = State.ERROR;
            lastError = text;
            seenServiceError = readServiceError();
        }
        Log.w(TAG, text);
        OcsDebug.event("ET", "start 失败 code=" + code + " · " + text);
        return code;
    }

    private static Context applicationContext(Context ctx) {
        Context app = ctx.getApplicationContext();
        return app != null ? app : ctx;
    }

    private static String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String describe(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        return (message == null || message.trim().isEmpty())
                ? t.getClass().getSimpleName()
                : message;
    }
}
