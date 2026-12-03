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
import java.util.List;

/**
 * 本机回环代理：内核写死要连 47984/47989/48010（TCP）与 47998/47999/48000（UDP），
 * 我们让它连 127.0.0.2 的同号端口，由这里转发到中继的公网端口。
 *
 * 这样面板只给任意端口也能用，客户端不需要任何端口设置。
 */
public final class LoopbackProxy {

    /** 内核要连的地址：回环别名；绑定失败会自动退回 127.0.0.1。 */
    public static final String LOCAL_HOST = "127.0.0.2";

    private static final int[][] DEFAULT_TCP = {
            {47984, 47984},
            {47989, 47989},
            {48010, 48010},
    };

    private static final int[][] DEFAULT_UDP = {
            {47998, 47998},
            {47999, 47999},
            {48000, 48000},
    };

    private static LoopbackProxy instance;

    private final List<ServerSocket> tcpServers = new ArrayList<>();
    private final List<DatagramSocket> udpServers = new ArrayList<>();
    private final List<Thread> workers = new ArrayList<>();

    private volatile boolean running;
    private String remoteHost = "";
    private String boundHost = LOCAL_HOST;
    private int[][] tcpMap = DEFAULT_TCP;
    private int[][] udpMap = DEFAULT_UDP;

    private LoopbackProxy() {
    }

    public static synchronized LoopbackProxy get() {
        if (instance == null) instance = new LoopbackProxy();
        return instance;
    }

    public synchronized boolean isRunning() {
        return running;
    }

    public synchronized String localHost() {
        return boundHost;
    }

    public synchronized String describe() {
        if (!running) return "未启动";
        return boundHost + " → " + remoteHost;
    }

    /** 启动（幂等）：同一远端只启动一次；换远端先停再起。 */
    public synchronized void start(String host, int[][] tcpPairs, int[][] udpPairs) throws Exception {
        int[][] tcpTarget = (tcpPairs == null || tcpPairs.length == 0) ? DEFAULT_TCP : tcpPairs;
        int[][] udpTarget = (udpPairs == null || udpPairs.length == 0) ? DEFAULT_UDP : udpPairs;

        if (running && host.equals(remoteHost)) {
            this.tcpMap = tcpTarget;
            this.udpMap = udpTarget;
            return;
        }
        stop();

        // 先置 running，再起线程（否则 accept/receive 线程首轮就退出）
        running = true;

        for (int[] pair : tcpTarget) {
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
                    // 换下一个候选地址
                }
            }
            if (ss == null) {
                stop();
                throw new IllegalStateException("本地 TCP 端口 " + localPort + " 绑定失败");
            }
            boundHost = used;
            tcpServers.add(ss);

            final ServerSocket bound = ss;
            Thread t = new Thread(() -> acceptLoop(bound, host, remotePort), "ocs-tcp-" + localPort);
            t.setDaemon(true);
            t.start();
            workers.add(t);
        }

        for (int[] pair : udpTarget) {
            final int localPort = pair[0];
            final int remotePort = pair[1];

            DatagramSocket ds = null;
            for (String candidate : new String[]{boundHost, "127.0.0.1"}) {
                try {
                    DatagramSocket s = new DatagramSocket(null);
                    s.setReuseAddress(true);
                    s.setReceiveBufferSize(4 * 1024 * 1024);
                    s.setSendBufferSize(4 * 1024 * 1024);
                    s.bind(new InetSocketAddress(InetAddress.getByName(candidate), localPort));
                    ds = s;
                    break;
                } catch (Exception ignored) {
                    // 换下一个候选地址
                }
            }
            if (ds == null) {
                stop();
                throw new IllegalStateException("本地 UDP 端口 " + localPort + " 绑定失败");
            }
            udpServers.add(ds);

            final DatagramSocket bound = ds;
            Thread t = new Thread(() -> udpLoop(bound, host, remotePort), "ocs-udp-" + localPort);
            t.setDaemon(true);
            t.start();
            workers.add(t);
        }

        this.remoteHost = host;
        this.tcpMap = tcpTarget;
        this.udpMap = udpTarget;
    }

    public synchronized void stop() {
        running = false;
        for (ServerSocket ss : tcpServers) {
            try { ss.close(); } catch (Exception ignored) { }
        }
        tcpServers.clear();
        for (DatagramSocket ds : udpServers) {
            try { ds.close(); } catch (Exception ignored) { }
        }
        udpServers.clear();
        workers.clear();
        remoteHost = "";
    }

    // ---------------- TCP ----------------

    private void acceptLoop(ServerSocket ss, String host, int remotePort) {
        while (running && !ss.isClosed()) {
            Socket in = null;
            try {
                in = ss.accept();
                final Socket client = in;
                Thread t = new Thread(() -> pump(client, host, remotePort), "ocs-fwd-" + remotePort);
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

    // ---------------- UDP ----------------

    private void udpLoop(DatagramSocket local, String host, int remotePort) {
        java.util.Map<String, DatagramSocket> sessions = new java.util.concurrent.ConcurrentHashMap<>();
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
                    upstream.connect(InetAddress.getByName(host), remotePort);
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
