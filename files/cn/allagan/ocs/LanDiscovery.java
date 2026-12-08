package cn.allagan.ocs;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 局域网 mDNS 探测（竞速协议 4/4）。
 *
 * 为什么要有它：地址服务能告诉手机「PC 上报了哪些地址」，但那条路要能连上服务器。
 * 手机和电脑在同一个 WiFi 时，其实完全可以**不经过服务器**：Sunshine 启动后会用 mDNS
 * 广播 `_nvstream._tcp`（Moonlight 的服务类型，不是 `_moonlight._tcp`），
 * 局域网里直接问一句就能拿到 IP 和端口。
 *
 * 用途有两处：
 *   1. 地址服务没返回、或者全都不通时，兜底直连（同一 WiFi 零配置）
 *   2. 与地址服务的候选一起参与竞速（kind=mdns，和 lan 同级优先）
 *
 * 注意：mDNS 只能证明「这个局域网里有一台串流电脑」，不能证明它就是用户输的那个用户码对应的电脑。
 * 所以**只在其它地址都失败后才用它**（见 ResolverActivity），避免在公共 WiFi 上连到陌生人的机器。
 */
public final class LanDiscovery {

    /** Sunshine / Moonlight 实际广播的服务类型。 */
    private static final String SERVICE_NVSTREAM = "_nvstream._tcp";
    /** 老写法，个别版本/中间件会用，顺手也查一下。 */
    private static final String SERVICE_MOONLIGHT = "_moonlight._tcp";

    public static final class Host {
        public final String host;
        public final int port;
        public final String name;

        Host(String host, int port, String name) {
            this.host = host;
            this.port = port > 0 ? port : 47989;
            this.name = name == null ? "" : name;
        }

        @Override
        public String toString() {
            return host + ":" + port + (name.isEmpty() ? "" : "（" + name + "）");
        }
    }

    public interface Callback {
        /** 在后台线程回调；hosts 可能为空（没有可发现的电脑，或系统不允许 mDNS）。 */
        void onDone(List<Host> hosts);
    }

    private LanDiscovery() {}

    /**
     * 扫一轮局域网，最多等 timeoutMs 毫秒。
     * 只回调一次，异常也回调空列表（调用方不需要 try/catch）。
     */
    public static void discover(Context ctx, int timeoutMs, Callback cb) {
        final List<Host> found = new ArrayList<>();
        final Map<String, NsdManager.DiscoveryListener> listeners = new LinkedHashMap<>();
        final boolean[] finished = new boolean[]{false};
        final Handler main = new Handler(Looper.getMainLooper());

        final NsdManager nsd;
        try {
            nsd = (NsdManager) ctx.getApplicationContext().getSystemService(Context.NSD_SERVICE);
            if (nsd == null) {
                OcsDebug.event("MDNS", "系统没有 NsdManager，跳过局域网发现");
                cb.onDone(snapshot(found));
                return;
            }
        } catch (Exception e) {
            OcsDebug.event("MDNS", "拿不到 NsdManager：" + e);
            cb.onDone(snapshot(found));
            return;
        }

        Runnable finish = () -> {
            synchronized (finished) {
                if (finished[0]) return;
                finished[0] = true;
            }
            for (NsdManager.DiscoveryListener l : new ArrayList<>(listeners.values())) {
                try { nsd.stopServiceDiscovery(l); } catch (Exception ignored) { }
            }
            List<Host> out = snapshot(found);
            OcsDebug.event("MDNS", "扫到 " + out.size() + " 台：" + out);
            cb.onDone(out);
        };

        for (final String type : new String[]{SERVICE_NVSTREAM, SERVICE_MOONLIGHT}) {
            NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
                @Override
                public void onDiscoveryStarted(String serviceType) { }

                @Override
                public void onServiceFound(NsdServiceInfo info) {
                    if (info == null) return;
                    try {
                        nsd.resolveService(info, new NsdManager.ResolveListener() {
                            @Override
                            public void onResolveFailed(NsdServiceInfo s, int errorCode) {
                                OcsDebug.event("MDNS", "解析失败 " + (s == null ? "?" : s.getServiceName()) + " code=" + errorCode);
                            }

                            @Override
                            public void onServiceResolved(NsdServiceInfo s) {
                                String ip = ipOf(s);
                                if (ip == null || ip.isEmpty()) return;
                                Host h = new Host(ip, s.getPort(), s.getServiceName());
                                synchronized (found) {
                                    for (Host old : found) {
                                        if (old.host.equals(h.host) && old.port == h.port) return;
                                    }
                                    found.add(h);
                                }
                                OcsDebug.event("MDNS", "发现 " + h);
                            }
                        });
                    } catch (Exception e) {
                        OcsDebug.event("MDNS", "resolveService 抛错：" + e);
                    }
                }

                @Override
                public void onServiceLost(NsdServiceInfo info) { }

                @Override
                public void onDiscoveryStopped(String serviceType) { }

                @Override
                public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                    OcsDebug.event("MDNS", "启动发现失败 " + serviceType + " code=" + errorCode);
                }

                @Override
                public void onStopDiscoveryFailed(String serviceType, int errorCode) { }
            };

            listeners.put(type, listener);
            try {
                nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener);
            } catch (Exception e) {
                OcsDebug.event("MDNS", "discoverServices(" + type + ") 抛错：" + e);
            }
        }

        main.postDelayed(finish, Math.max(300, timeoutMs));
    }

    private static java.util.List<Host> snapshot(java.util.List<Host> list) {
        synchronized (list) { return new ArrayList<>(list); }
    }

    /** 从解析结果里取 IP。API 34 起 getHost() 可能为 null，要看 getHostAddresses()。 */
    private static String ipOf(NsdServiceInfo s) {
        try {
            InetAddress a = s.getHost();
            if (a != null) return a.getHostAddress();
        } catch (Exception ignored) { }

        if (Build.VERSION.SDK_INT >= 34) {
            try {
                // 注意：API 34 的 getHostAddresses() 返回 List<InetAddress>，不是数组
                java.util.List<InetAddress> all = s.getHostAddresses();
                if (all != null && !all.isEmpty() && all.get(0) != null) {
                    return all.get(0).getHostAddress();
                }
            } catch (Exception ignored) { }
        }
        return null;
    }
}
