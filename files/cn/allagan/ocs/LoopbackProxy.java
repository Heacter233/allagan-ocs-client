package cn.allagan.ocs;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 本机回环代理（多路由版）：
 * 每张卡片占用一个 127.0.0.N 别名，内核连 127.0.0.N:标准端口，
 * 这里把它转发到该卡片对应中继的公网端口。
 *
 * 这样 Moonlight 会把每个 127.0.0.N 当成一台独立主机，多 PC 不会互相覆盖。
 */
public final class LoopbackProxy {

    /** 第一张卡片用 127.0.0.2，之后递增。 */
    public static final String FIRST_HOST = "127.0.0.2";

    private static final int[][] DEFAULT_TCP = {
            {47984, 47984}, {47989, 47989}, {48010, 48010},
    };
    private static final int[][] DEFAULT_UDP = {
            {47998, 47998}, {47999, 47999}, {48000, 48000},
    };

    private static final class Route {
        String host;
        int[][] tcp;
        int[][] udp;
        final List<ServerSocket> tcpServers = new ArrayList<>();
        final List<DatagramSocket> udpServers = new ArrayList<>();
        final List<Thread> workers = new ArrayList<>();
    }

    private static final LoopbackProxy INSTANCE = new LoopbackProxy();
    private final Map<String, Route> routes = new HashMap<>();
    private boolean running = true;

    private LoopbackProxy() {
    }

    public static LoopbackProxy get() {
        return INSTANCE;
    }

    /** 选一个尚未占用的 127.0.0.N。 */
    public static synchronized String nextLocalIp() {
        return nextLocalIp(null);
    }

    /** 选一个既不在活跃路由、也不在 taken（已建卡片）里的地址。 */
    public static synchronized String nextLocalIp(java.util.Set<String> taken) {
        for (int i = 2; i < 250; i++) {
            String ip = "127.0.0." + i;
            if (INSTANCE.routes.containsKey(ip)) continue;
            if (taken != null && taken.contains(ip)) continue;
            return ip;
        }
        return FIRST_HOST;
    }

    /** 单路由兼容：等价于 startRoute(FIRST_HOST, ...)。 */
    public synchronized void start(String host, int[][] tcpPairs, int[][] udpPairs) throws Exception {
        startRoute(FIRST_HOST, host, tcpPairs, udpPairs);
    }

    public synchronized String startRoute(String localIp, String host, int[][] tcpPairs, int[][] udpPairs) throws Exception {
        int[][] tcpTarget = (tcpPairs == null || tcpPairs.length == 0) ? DEFAULT_TCP : tcpPairs;
        int[][] udpTarget = (udpPairs == null || udpPairs.length == 0) ? DEFAULT_UDP : udpPairs;

        // 幂等：同一地址、同一目标、同一端口表时直接复用（重建会打断正在跑的 UDP 流）
        if (routes.containsKey(localIp)) {
            Route existing = routes.get(localIp);
            if (existing != null && existing.host.equals(host)
                    && samePairs(existing.tcp, tcpTarget) && samePairs(existing.udp, udpTarget)) {
                OcsDebug.event("PROXY", "复用已有路由 " + localIp + "（未重建）");
                return localIp;
            }
            OcsDebug.event("PROXY", "端口表变化，重建路由 " + localIp);
            stopRoute(localIp);
        }

        Route route = new Route();
        route.host = host;
        route.tcp = tcpTarget;
        route.udp = udpTarget;

        InetAddress local;
        try {
            local = InetAddress.getByName(localIp);
        } catch (Exception e) {
            throw new IllegalStateException("本地地址不可用：" + localIp);
        }

        running = true;

        for (int[] pair : tcpTarget) {
            final int localPort = pair[0];
            final int remotePort = pair[1];
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            try {
                ss.bind(new InetSocketAddress(local, localPort));
            } catch (Exception e) {
                ss.close();
                cleanup(route);
                throw new IllegalStateException("本地 TCP 端口 " + localPort + " 绑定失败");
            }
            route.tcpServers.add(ss);
            final ServerSocket bound = ss;
            Thread t = new Thread(() -> acceptLoop(bound, route, remotePort), "ocs-tcp-" + localIp + "-" + localPort);
            t.setDaemon(true);
            t.start();
            route.workers.add(t);
        }

        for (int[] pair : udpTarget) {
            final int localPort = pair[0];
            final int remotePort = pair[1];
            DatagramSocket ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.setReceiveBufferSize(4 * 1024 * 1024);
            ds.setSendBufferSize(4 * 1024 * 1024);
            try {
                ds.bind(new InetSocketAddress(local, localPort));
            } catch (Exception e) {
                ds.close();
                cleanup(route);
                throw new IllegalStateException("本地 UDP 端口 " + localPort + " 绑定失败");
            }
            route.udpServers.add(ds);
            final DatagramSocket bound = ds;
            Thread t = new Thread(() -> udpLoop(bound, route, remotePort), "ocs-udp-" + localIp + "-" + localPort);
            t.setDaemon(true);
            t.start();
            route.workers.add(t);
        }

        routes.put(localIp, route);
        OcsDebug.event("PROXY", "路由就绪 " + localIp + " → " + host + " · TCP " + route.tcp.length + " 条 · UDP " + route.udp.length + " 条");
        return localIp;
    }

    private static boolean samePairs(int[][] a, int[][] b) {
        if (a == null || b == null) return a == b;
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i].length != b[i].length) return false;
            for (int j = 0; j < a[i].length; j++) if (a[i][j] != b[i][j]) return false;
        }
        return true;
    }

    private static void cleanup(Route route) {
        for (ServerSocket ss : route.tcpServers) { try { ss.close(); } catch (Exception ignored) { } }
        for (DatagramSocket ds : route.udpServers) { try { ds.close(); } catch (Exception ignored) { } }
        route.tcpServers.clear();
        route.udpServers.clear();
    }

    public synchronized void stopRoute(String localIp) {
        Route route = routes.remove(localIp);
        if (route == null) return;
        for (ServerSocket ss : route.tcpServers) {
            try { ss.close(); } catch (Exception ignored) { }
        }
        for (DatagramSocket ds : route.udpServers) {
            try { ds.close(); } catch (Exception ignored) { }
        }
        route.workers.clear();
    }

    public synchronized void stop() {
        for (String ip : new ArrayList<>(routes.keySet())) stopRoute(ip);
    }

    public synchronized boolean isRunning() {
        return !routes.isEmpty();
    }

    public synchronized String localHost() {
        return routes.isEmpty() ? FIRST_HOST : routes.keySet().iterator().next();
    }

    public synchronized String describe() {
        if (routes.isEmpty()) return "未启动";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Route> e : routes.entrySet()) {
            if (sb.length() > 0) sb.append(" | ");
            Route r = e.getValue();
            int httpPort = 0;
            for (int[] pair : r.tcp) if (pair[0] == 47989) httpPort = pair[1];
            sb.append(e.getKey()).append(" → ").append(r.host)
              .append(" (47989→").append(httpPort).append(")");
        }
        return sb.toString();
    }

    // ---------------- TCP ----------------

    private void acceptLoop(ServerSocket ss, Route route, int remotePort) {
        while (running && !ss.isClosed()) {
            Socket in = null;
            try {
                in = ss.accept();
                final Socket client = in;
                Thread t = new Thread(() -> pump(client, route.host, remotePort), "ocs-fwd-" + remotePort);
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (!running || ss.isClosed()) return;
                closeQuietly(in);
            }
        }
    }

    private void pump(Socket in, String host, int remotePort) {
        Socket out = null;
        try {
            out = new Socket();
            out.connect(new InetSocketAddress(host, remotePort), 8000);
            out.setTcpNoDelay(true);
            in.setTcpNoDelay(true);

            final Socket a = in;
            final Socket b = out;
            final java.util.concurrent.atomic.AtomicLong upBytes = new java.util.concurrent.atomic.AtomicLong();
            final java.util.concurrent.atomic.AtomicLong downBytes = new java.util.concurrent.atomic.AtomicLong();
            OcsDebug.event("PROXY", "新建 TCP 会话 → " + host + ":" + remotePort);
            Thread up = new Thread(() -> copy(a, b, upBytes), "ocs-up");
            Thread down = new Thread(() -> copy(b, a, downBytes), "ocs-down");
            up.setDaemon(true);
            down.setDaemon(true);
            up.start();
            down.start();
            if (OcsDebug.recording()) {
                Thread meter = new Thread(() -> {
                    long lastUp = 0, lastDown = 0;
                    while (running && !a.isClosed() && !b.isClosed()) {
                        try { Thread.sleep(5000L); } catch (InterruptedException e) { return; }
                        long cu = upBytes.get(), cd = downBytes.get();
                        OcsDebug.event("PROXY", "TCP " + host + ":" + remotePort
                                + " ↑" + OcsDebug.human(cu - lastUp) + "/5s ↓" + OcsDebug.human(cd - lastDown) + "/5s");
                        lastUp = cu;
                        lastDown = cd;
                    }
                }, "ocs-meter");
                meter.setDaemon(true);
                meter.start();
            }
        } catch (Exception e) {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    private static void copy(Socket from, Socket to) {
        copy(from, to, null);
    }

    private static void copy(Socket from, Socket to, java.util.concurrent.atomic.AtomicLong counter) {
        byte[] buf = new byte[32 * 1024];
        try (InputStream is = from.getInputStream(); OutputStream os = to.getOutputStream()) {
            int n;
            while ((n = is.read(buf)) >= 0) {
                os.write(buf, 0, n);
                os.flush();
                if (counter != null) counter.addAndGet(n);
            }
        } catch (Exception ignored) {
        } finally {
            try { to.shutdownOutput(); } catch (Exception ignored) { }
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try { s.close(); } catch (Exception ignored) { }
    }

    // ---------------- UDP ----------------

    private void udpLoop(DatagramSocket local, Route route, int remotePort) {
        Map<String, DatagramSocket> sessions = new HashMap<>();
        byte[] buf = new byte[65535];

        while (running && !local.isClosed()) {
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            try {
                local.receive(packet);
            } catch (Exception e) {
                if (!running || local.isClosed()) return;
                continue;
            }

            String key = packet.getAddress().getHostAddress() + ":" + packet.getPort();
            DatagramSocket upstream = sessions.get(key);
            if (upstream == null) {
                try {
                    upstream = new DatagramSocket();
                    upstream.setReceiveBufferSize(4 * 1024 * 1024);
                    upstream.setSendBufferSize(4 * 1024 * 1024);
                    upstream.connect(InetAddress.getByName(route.host), remotePort);
                } catch (Exception e) {
                    continue;
                }
                sessions.put(key, upstream);
                final DatagramSocket up = upstream;
                final InetAddress clientAddr = packet.getAddress();
                final int clientPort = packet.getPort();
                Thread r = new Thread(() -> udpReader(up, local, clientAddr, clientPort), "ocs-udp-back");
                r.setDaemon(true);
                r.start();
            }

            try {
                upstream.send(new DatagramPacket(packet.getData(), packet.getLength()));
            } catch (Exception ignored) {
            }
        }
    }

    private void udpReader(DatagramSocket upstream, DatagramSocket local, InetAddress clientAddr, int clientPort) {
        byte[] buf = new byte[65535];
        while (running && !upstream.isClosed()) {
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            try {
                upstream.receive(packet);
                local.send(new DatagramPacket(packet.getData(), packet.getLength(), clientAddr, clientPort));
            } catch (Exception e) {
                return;
            }
        }
    }
}
