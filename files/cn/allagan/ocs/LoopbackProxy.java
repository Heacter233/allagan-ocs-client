package cn.allagan.ocs;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * 本机回环代理：内核写死要连 47984/47989/48010，我们让它连 127.0.0.2 的同号端口，
 * 由这里转发到中继的公网端口（面板 NAT 后的端口）。
 *
 * 这样面板只给任意端口也能用，客户端不需要任何端口设置。
 * 目前只做 TCP 三条；UDP（47998/47999/48000）后续补。
 */
public final class LoopbackProxy {

    /** 内核要连的地址：固定回环别名，不占用 127.0.0.1（避免与其它调试服务冲突）。 */
    public static final String LOCAL_HOST = "127.0.0.2";

    /** 内核固定端口 → 中继公网端口。 */
    private static final int[][] DEFAULT_MAP = {
            {47984, 47984},
            {47989, 47989},
            {48010, 48010},
    };

    private static LoopbackProxy instance;

    private final List<ServerSocket> servers = new ArrayList<>();
    private final List<Thread> workers = new ArrayList<>();
    private volatile boolean running;
    private String remoteHost = "";
    private String boundHost = LOCAL_HOST;

    public synchronized String localHost() { return boundHost; }
    private int[][] map = DEFAULT_MAP;

    private LoopbackProxy() {
    }

    public static synchronized LoopbackProxy get() {
        if (instance == null) instance = new LoopbackProxy();
        return instance;
    }

    public synchronized boolean isRunning() {
        return running;
    }

    public synchronized String describe() {
        if (!running) return "未启动";
        StringBuilder sb = new StringBuilder(remoteHost).append(" ← ");
        for (int[] pair : map) sb.append(pair[0]).append("→").append(pair[1]).append(' ');
        return sb.toString().trim();
    }

    /** 启动（幂等）：同一远端只启动一次；换远端会先停再起。 */
    public synchronized void start(String host, int[][] tcpMap) throws Exception {
        int[][] target = (tcpMap == null || tcpMap.length == 0) ? DEFAULT_MAP : tcpMap;
        if (running && host.equals(remoteHost)) {
            this.map = target;
            return;
        }
        stop();

        this.running = true;

        for (int[] pair : target) {
            final int localPort = pair[0];
            final int remotePort = pair[1];
            ServerSocket ss = null;
            String used = LOCAL_HOST;
            for (String candidate : new String[]{LOCAL_HOST, "127.0.0.1"}) {
                try {
                    ServerSocket s = new ServerSocket();
                    s.setReuseAddress(true);
                    s.bind(new InetSocketAddress(InetAddress.getByName(candidate), localPort));
                    ss = s;
                    used = candidate;
                    break;
                } catch (Exception ignored) {
                }
            }
            if (ss == null) {
                stop();
                throw new IllegalStateException("本地端口 " + localPort + " 绑定失败（127.0.0.2 / 127.0.0.1 都不可用）");
            }
            boundHost = used;
            servers.add(ss);
            final ServerSocket bound = ss;
            Thread t = new Thread(() -> acceptLoop(bound, host, remotePort), "ocs-proxy-" + localPort);
            t.setDaemon(true);
            t.start();
            workers.add(t);
        }

        this.remoteHost = host;
        this.map = target;
    }

    public synchronized void stop() {
        for (ServerSocket ss : servers) {
            try { ss.close(); } catch (Exception ignored) { }
        }
        servers.clear();
        workers.clear();
        running = false;
        remoteHost = "";
    }

    private void acceptLoop(ServerSocket ss, String host, int remotePort) {
        while (running && !ss.isClosed()) {
            try {
                Socket in = ss.accept();
                Thread t = new Thread(() -> pump(in, host, remotePort), "ocs-fwd-" + remotePort);
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (!running || ss.isClosed()) return;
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
            Thread up = new Thread(() -> copy(a, b), "ocs-up");
            Thread down = new Thread(() -> copy(b, a), "ocs-down");
            up.setDaemon(true);
            down.setDaemon(true);
            up.start();
            down.start();
        } catch (Exception e) {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    private static void copy(Socket from, Socket to) {
        byte[] buf = new byte[32 * 1024];
        try (InputStream is = from.getInputStream(); OutputStream os = to.getOutputStream()) {
            int n;
            while ((n = is.read(buf)) >= 0) {
                os.write(buf, 0, n);
                os.flush();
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
}