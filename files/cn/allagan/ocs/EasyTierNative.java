package cn.allagan.ocs;

import android.util.Log;

/**
 * EasyTier 原生库（libocs_easytier_jni.so）的薄封装。
 *
 * <p>只做两件事：加载动态库、声明 JNI 方法。加载结果缓存在 {@link #loaded}，
 * 加载失败不会把异常抛给调用方，详情见 {@link #loadError}。</p>
 *
 * <p>JNI 约定（由 native 侧实现）：</p>
 * <ul>
 *   <li>{@link #nativeStart(String, String, String, String)}：返回 0 表示已发起启动，
 *       非 0 为错误码（负数）。</li>
 *   <li>{@link #nativeSetTunFd(int)}：在建立 tun 后把 fd 交给内核，成功返回 true。</li>
 *   <li>{@link #nativeStop()}：停止内核并释放资源，成功返回 true。</li>
 * </ul>
 */
public final class EasyTierNative {

    private static final String TAG = "EasyTierNative";
    private static final String LIBRARY_NAME = "ocs_easytier_jni";

    /** 原生库是否加载成功；为 false 时不要调用任何 native 方法。 */
    public static volatile int lastStartCode = -99;
    public static volatile boolean lastFdOk = false;
    public static volatile boolean loaded = false;

    /** 加载失败原因（成功时为 null）。 */
    public static volatile String loadError = null;

    static {
        try {
            System.loadLibrary(LIBRARY_NAME);
            loaded = true;
            loadError = null;
        } catch (UnsatisfiedLinkError e) {
            loaded = false;
            loadError = "EasyTier 原生库 " + LIBRARY_NAME + " 加载失败，可能是当前 ABI 未打包该库。";
            Log.w(TAG, loadError, e);
        } catch (SecurityException e) {
            loaded = false;
            loadError = "EasyTier 原生库 " + LIBRARY_NAME + " 被安全策略拒绝加载。";
            Log.w(TAG, loadError, e);
        } catch (Throwable t) {
            // 类初始化失败不能把调用方带崩，降级为“未加载”。
            loaded = false;
            loadError = "EasyTier 原生库 " + LIBRARY_NAME + " 初始化异常：" + describe(t);
            Log.w(TAG, loadError, t);
        }
    }

    private EasyTierNative() {
    }

    /**
     * 启动 EasyTier 内核。
     *
     * @param network 网络名（必填）
     * @param secret  网络密钥（可为空）
     * @param peers   对等节点，逗号分隔（可为空）
     * @param ipv4    本机虚拟 IPv4（可为空，由服务端分配）
     * @return 0 表示成功发起，负数为错误码
     */
    public static native int nativeStart(String network, String secret, String peers, String ipv4);

    /**
     * 带打洞模式的启动（新签名）。
     *
     * @param mode tcp（默认，禁用 UDP 打洞）/ udp / auto
     * @return 0 表示成功发起，非 0 为错误码
     */
    public static native int nativeStartEx(String network, String secret, String peers, String ipv4, String mode);

    /**
     * 把 EasyTier 内核自己的日志写进指定文件（DEBUG 模式用）。
     *
     * @param path 日志文件绝对路径
     * @return true 表示已接上
     */
    public static native boolean nativeStartLogFile(String path);

    /**
     * 尽力把内核日志接到文件；旧 so 没有这个方法时安静跳过。
     */
    public static boolean logToFile(String path) {
        if (path == null || path.trim().isEmpty()) return false;
        try {
            return nativeStartLogFile(path);
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "内核日志落文件不可用（旧 so）", e);
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "内核日志落文件失败", t);
            return false;
        }
    }

    /**
     * 优先走带模式的版本；旧内核库没有 nativeStartEx 时退回四参数版本（模式被忽略）。
     */
    public static int start(String network, String secret, String peers, String ipv4, String mode) {
        try {
            return nativeStartEx(network, secret, peers, ipv4, mode);
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "nativeStartEx 不可用，退回 nativeStart（P2P 模式参数被忽略）", e);
            return nativeStart(network, secret, peers, ipv4);
        }
    }

    /**
     * 把已经建立的 tun 文件描述符交给内核。
     *
     * @param fd VpnService 返回的 fd
     * @return true 表示内核已接管该 fd
     */
    public static native boolean nativeSetTunFd(int fd);

    /**
     * 停止内核并释放资源。可重复调用。
     *
     * @return true 表示已停止
     */
    public static native boolean nativeStop();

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
