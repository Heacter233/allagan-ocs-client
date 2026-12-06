package cn.allagan.ocs;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

/**
 * EasyTier 的 VpnService 宿主。
 *
 * <p>只做三件事：建立 TUN、把 fd 交给原生内核、维持前台通知。</p>
 *
 * <p>建立顺序（固定）：</p>
 * <ol>
 *   <li>{@code startForeground()}，先满足 startForegroundService 的 5 秒时限；</li>
 *   <li>{@link VpnService.Builder} 组装 TUN 参数并 {@code establish()}，
 *       这里<b>不</b>调用 {@code prepare()}——授权由界面在启动服务前完成；</li>
 *   <li>{@code nativeStart()} 发起内核，成功后把 fd 交给 {@code nativeSetTunFd()}。</li>
 * </ol>
 *
 * <p>任一步失败：把原因写进 {@link #lastError}，然后 {@code stopSelf()}。
 * 界面轮询该静态字段即可展示失败原因（见 {@link EasyTierManager}）。</p>
 */
public class EasyTierVpnService extends VpnService {

    private static final String TAG = "EasyTierVpnService";

    /** 停止隧道；可由通知动作或外部 startService 触发。 */
    public static final String ACTION_STOP = "cn.allagan.ocs.action.STOP_EASYTIER";

    /** Intent extra：网络名（必填）。 */
    public static final String EXTRA_NET_NAME = "net_name";
    /** Intent extra：网络密钥，可为空。 */
    public static final String EXTRA_NET_SECRET = "net_secret";
    /** Intent extra：对等节点，逗号分隔，可为空。 */
    public static final String EXTRA_PEERS = "peers";
    /** Intent extra：本机虚拟 IPv4，空串表示由服务端分配。 */
    public static final String EXTRA_IPV4 = "ipv4";

    /** {@link EasyTierManager} 使用的同名参数别名，两套键都认。 */
    private static final String EXTRA_NET_NAME_ALIAS = "network";
    private static final String EXTRA_NET_SECRET_ALIAS = "secret";

    private static final String CHANNEL_ID = "ocs_easytier";
    private static final String CHANNEL_NAME = "EasyTier 隧道";
    private static final int NOTIFICATION_ID = 197;

    /** TUN 参数：固定网段，MTU 1380，不设 DNS、不限制应用。 */
    private static final String TUN_ADDRESS = "10.126.127.250";
    private static final int TUN_PREFIX = 24;
    private static final String TUN_ROUTE = "10.126.127.0";
    private static final int TUN_MTU = 1380;

    /** 最近一次失败原因；成功或未启动时为 null。界面直接读这个字段。 */
    public static volatile String lastError = null;

    /** 隧道是否已建立（fd 已交给内核）。多进程不适用，应用内单进程有效。 */
    private static volatile boolean running = false;

    private final Object lock = new Object();
    private ParcelFileDescriptor tunFd;
    /** nativeStart 已成功、需要 nativeStop 收尾。 */
    private boolean nativeStarted;

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 1. 先挂前台通知：startForegroundService 起的服务必须尽快 startForeground。
        startForeground(NOTIFICATION_ID, buildNotification());

        // 停止入口：通知动作或外部显式请求。
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // 已在运行时的重复启动视为幂等。
        if (running) {
            return START_NOT_STICKY;
        }
        startTunnel(intent);
        return START_NOT_STICKY;
    }

    /**
     * 建 TUN → nativeStart → 交 fd。全程在主线程完成（establish 与 nativeStart 都是快速返回的调用）。
     */
    private void startTunnel(Intent intent) {
        synchronized (lock) {
            if (running) {
                return;
            }
            // 清掉上一轮的错误，避免界面把旧错误当成本轮失败。
            lastError = null;

            if (intent == null) {
                fail("服务被系统重建但缺少网络参数");
                return;
            }

            String network = readExtra(intent, EXTRA_NET_NAME, EXTRA_NET_NAME_ALIAS);
            String secret = readExtra(intent, EXTRA_NET_SECRET, EXTRA_NET_SECRET_ALIAS);
            String peers = readExtra(intent, EXTRA_PEERS, null);
            String ipv4 = readExtra(intent, EXTRA_IPV4, null);

            if (network.isEmpty()) {
                fail("网络名为空，无法建立 EasyTier 隧道");
                return;
            }
            if (!nativeReady()) {
                String reason = nativeLoadError();
                fail(reason == null || reason.trim().isEmpty() ? "EasyTier 原生库未加载" : reason);
                return;
            }

            // DEBUG 模式：先把内核日志接到当前会话文件
            if (OcsDebug.recording()) {
                boolean ok = EasyTierNative.logToFile(OcsDebug.lastFilePath(getApplicationContext()));
                OcsDebug.event("ET", "内核日志落文件：" + (ok ? "已接上" : "不可用"));
            }

            // 2. 建 TUN：只配置地址/路由/MTU，不设 DNS、不限制应用。
            ParcelFileDescriptor pfd;
            try {
                Builder builder = new Builder();
                builder.setSession("亚拉戈中继隧道");
                builder.addAddress(TUN_ADDRESS, TUN_PREFIX);
                builder.addRoute(TUN_ROUTE, TUN_PREFIX);
                builder.setMtu(TUN_MTU);
                pfd = builder.establish();
            } catch (Throwable t) {
                fail("建立 TUN 失败：" + describe(t));
                return;
            }
            if (pfd == null) {
                // 未授权、或用户/系统收回了 VPN 权限。
                fail("TUN 建立失败：未获得 VPN 授权，请先调用 VpnService.prepare()");
                return;
            }

            // 3. 发起内核（带 P2P 打洞模式：默认 TCP，禁用 UDP 打洞）
            int rc;
            try {
                rc = EasyTierNative.start(network, secret, peers, ipv4,
                        Config.p2pMode(getApplicationContext()));
            } catch (Throwable t) {
                closeQuietly(pfd);
                fail("启动 EasyTier 内核异常：" + describe(t));
                return;
            }
            if (rc != 0) {
                closeQuietly(pfd);
                fail("启动 EasyTier 内核失败，错误码 " + rc);
                return;
            }
            EasyTierNative.lastStartCode = rc;
            nativeStarted = true;

            // 4. 把 fd 交给内核。
            boolean accepted;
            try {
                accepted = EasyTierNative.nativeSetTunFd(pfd.getFd());
                EasyTierNative.lastFdOk = accepted;
            } catch (Throwable t) {
                closeQuietly(pfd);
                stopNative();
                fail("交出 TUN fd 异常：" + describe(t));
                return;
            }
            if (!accepted) {
                closeQuietly(pfd);
                stopNative();
                fail("EasyTier 内核拒绝接管 TUN fd");
                return;
            }

            tunFd = pfd;
            running = true;
            notifyManagerStarted();
            Log.i(TAG, "EasyTier 隧道已建立");
            OcsDebug.event("ET", "隧道已建立 · ipv4=" + ipv4 + " · peers=" + peers
                    + " · mode=" + Config.describeP2p(Config.p2pMode(getApplicationContext())));
        }
    }

    @Override
    public void onRevoke() {
        // 系统收回 VPN 权限（用户关闭或切换到别的 VPN），按停止处理。
        lastError = "VPN 权限已被系统收回";
        stopSelf();
    }

    @Override
    public void onDestroy() {
        ParcelFileDescriptor fd;
        synchronized (lock) {
            running = false;
            fd = tunFd;
            tunFd = null;
            // 先停内核，再关 fd：内核可能仍持有这个描述符。
            stopNative();
        }
        closeQuietly(fd);

        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }

        // 失败退出要保留错误状态，不能被“已停止”覆盖。
        if (lastError == null) {
            notifyManagerStopped();
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- 通知

    /** 兼容 minSdk 21：渠道只在 26+ 创建。 */
    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("EasyTier 中继隧道的前台常驻通知");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
            builder.setPriority(Notification.PRIORITY_LOW);
        }
        builder.setSmallIcon(smallIcon())
                .setContentTitle("亚拉戈中继隧道")
                .setContentText("EasyTier 运行中")
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(openAppIntent())
                .addAction(stopAction());
        return builder.build();
    }

    /** 用应用图标当小图标：本项目不新增 drawable 资源。 */
    private int smallIcon() {
        try {
            int icon = getApplicationInfo().icon;
            if (icon != 0) {
                return icon;
            }
        } catch (Throwable ignored) {
            // 落到系统图标
        }
        return android.R.drawable.stat_sys_warning;
    }

    private PendingIntent openAppIntent() {
        Intent open = new Intent(this, CardsActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(this, 0, open, flags);
    }

    /** 通知里的“停止”动作，落到本服务（此时服务正在前台，不存在后台启动限制）。 */
    private Notification.Action stopAction() {
        Intent stop = new Intent(this, EasyTierVpnService.class);
        stop.setAction(ACTION_STOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pending = PendingIntent.getService(this, 1, stop, flags);
        return new Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel, "停止", pending).build();
    }

    // ---------------------------------------------------------------- 停止入口

    /** 供界面调用：停止隧道。服务不存在时也安全。 */
    public static void stop(Context context) {
        if (context == null) {
            return;
        }
        try {
            Context app = context.getApplicationContext();
            (app != null ? app : context).stopService(new Intent(context, EasyTierVpnService.class));
        } catch (Throwable t) {
            Log.w(TAG, "停止 EasyTier 隧道失败", t);
        }
    }

    /** 隧道是否已建立。 */
    public static boolean isRunning() {
        return running;
    }

    // ---------------------------------------------------------------- 内部工具

    private void fail(String message) {
        lastError = message;
        Log.w(TAG, message);
        OcsDebug.event("ET", "隧道失败 · " + message);
        notifyManagerError(message);
        stopSelf();
    }

    private void stopNative() {
        if (!nativeStarted) {
            return;
        }
        nativeStarted = false;
        try {
            EasyTierNative.nativeStop();
        } catch (Throwable t) {
            Log.w(TAG, "停止 EasyTier 内核失败", t);
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd == null) {
            return;
        }
        try {
            pfd.close();
        } catch (Throwable t) {
            Log.w(TAG, "关闭 TUN fd 失败", t);
        }
    }

    /** 主键缺失时回退到别名键；返回去空白后的非 null 字符串。 */
    private static String readExtra(Intent intent, String key, String aliasKey) {
        String value = intent.getStringExtra(key);
        if ((value == null || value.isEmpty()) && aliasKey != null) {
            value = intent.getStringExtra(aliasKey);
        }
        return value == null ? "" : value.trim();
    }

    private static boolean nativeReady() {
        try {
            return EasyTierNative.loaded;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String nativeLoadError() {
        try {
            return EasyTierNative.loadError;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void notifyManagerStarted() {
        try {
            EasyTierManager.onServiceStarted();
        } catch (Throwable t) {
            Log.w(TAG, "回调 EasyTierManager 启动状态失败", t);
        }
    }

    private static void notifyManagerStopped() {
        try {
            EasyTierManager.onServiceStopped();
        } catch (Throwable t) {
            Log.w(TAG, "回调 EasyTierManager 停止状态失败", t);
        }
    }

    private static void notifyManagerError(String message) {
        try {
            EasyTierManager.onServiceError(message);
        } catch (Throwable t) {
            Log.w(TAG, "回调 EasyTierManager 错误状态失败", t);
        }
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
