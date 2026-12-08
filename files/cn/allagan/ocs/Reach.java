package cn.allagan.ocs;

import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 候选地址竞速（竞速协议 2/4）。
 *
 * 为什么需要它：地址服务可能同时给出「局域网 / 公网 IPv6 / UPnP / 中继」好几个地址，
 * 手机在不同网络下只有一个能通。挨个试会一串 3 秒超时（用户看到的是"转圈很久然后失败"）。
 *
 * 策略：局域网候选立刻起探，其余 250ms 后并行；**首个 TCP 47989 连通即采用**。
 * 失败必须区分开：「拒绝连接」= 电脑在、串流服务没起；「超时/不可达」= 网络根本不通。
 * 这两者对用户的下一步动作完全不同，不能糊成一句"连接失败"。
 */
public final class Reach {

    /** 一个待探测的地址。kind 用于日志与人话：lan / mdns / public6 / upnp4 / relay / direct。 */
    public static final class Cand {
        public final String kind;
        public final String host;
        public final int port;
        public final int priority;

        public Cand(String kind, String host, int port, int priority) {
            this.kind = kind == null ? "" : kind;
            this.host = host == null ? "" : host.trim();
            this.port = port > 0 ? port : 47989;
            this.priority = priority;
        }

        public String label() {
            if ("lan".equals(kind)) return "局域网";
            if ("mdns".equals(kind)) return "局域网(mDNS)";
            if ("public6".equals(kind)) return "公网 IPv6";
            if ("upnp4".equals(kind)) return "公网 IPv4";
            if ("relay".equals(kind)) return "中继";
            return kind.isEmpty() ? "直连" : kind;
        }

        @Override
        public String toString() {
            return label() + " " + host + ":" + port;
        }
    }

    /** 单次探测结果。result 取值：ok / refused / timeout / unreachable / unresolved / error。 */
    public static final class Attempt {
        public final Cand cand;
        public final String result;
        public final int ms;

        Attempt(Cand cand, String result, int ms) {
            this.cand = cand;
            this.result = result;
            this.ms = ms;
        }
    }

    public static final class Result {
        public final Cand winner;
        public final long elapsedMs;
        public final List<Attempt> attempts;
        /** 全部失败时的归类：refused（服务没起）/ timeout（网络不通）/ mixed；有 winner 时为空。 */
        public final String failure;

        Result(Cand winner, long elapsedMs, List<Attempt> attempts, String failure) {
            this.winner = winner;
            this.elapsedMs = elapsedMs;
            this.attempts = attempts;
            this.failure = failure;
        }

        public boolean ok() {
            return winner != null;
        }

        public String attemptsText() {
            StringBuilder sb = new StringBuilder();
            for (Attempt a : attempts) {
                if (sb.length() > 0) sb.append("；");
                sb.append(a.cand.label()).append(' ').append(a.cand.host).append(':').append(a.cand.port)
                        .append(" → ").append(whyText(a.result)).append(' ').append(a.ms).append("ms");
            }
            return sb.toString();
        }

        public static String whyText(String result) {
            if ("ok".equals(result)) return "通";
            if ("refused".equals(result)) return "拒绝连接";
            if ("timeout".equals(result)) return "超时";
            if ("unreachable".equals(result)) return "不可达";
            if ("unresolved".equals(result)) return "解析失败";
            return "失败";
        }

        /** 给用户看的结论（不含地址列表）。 */
        public String message() {
            if (ok()) return "连上 " + winner.label() + " " + winner.host + ":" + winner.port
                    + "（" + elapsedMs + "ms）";
            if ("refused".equals(failure)) {
                return "地址都通，但串流服务没在跑：电脑上的 Sunshine 没启动（或 47989 没监听）。"
                        + "启动后重试即可。";
            }
            if ("timeout".equals(failure)) {
                return "所有地址都超时：手机和电脑不在同一网络，或端口被防火墙/路由器拦了。"
                        + "同一 WiFi 下连不上时，检查路由器是否开了 AP 隔离。";
            }
            return "没有可用的连接地址：解析和探测都没成功。";
        }
    }

    private Reach() {}

    /**
     * 竞速探测。
     *
     * @param input          候选（可含重复，内部按 host:port 去重）
     * @param wanDelayMs     非局域网候选的起探延迟（局域网先跑，自然优先）
     * @param connectMs      单次 TCP 连接超时
     * @param budgetMs       整轮预算；超时按"没连上"返回已收集到的结果
     */
    public static Result race(List<Cand> input, int wanDelayMs, int connectMs, int budgetMs) {
        long t0 = System.currentTimeMillis();

        // 去重：同一 host:port 只探一次，保留优先级最高的 kind
        Map<String, Cand> uniq = new LinkedHashMap<>();
        for (Cand c : input) {
            if (c == null || c.host.isEmpty()) continue;
            String key = c.host + ":" + c.port;
            Cand old = uniq.get(key);
            if (old == null || c.priority > old.priority) uniq.put(key, c);
        }
        List<Cand> cands = new ArrayList<>(uniq.values());
        // 局域网优先（mDNS 与 lan 同级，仍排在其他之前）
        java.util.Collections.sort(cands, (a, b) -> Integer.compare(b.priority, a.priority));

        final Object lock = new Object();
        final List<Attempt> attempts = java.util.Collections.synchronizedList(new ArrayList<Attempt>());
        final Cand[] winner = new Cand[1];
        final int[] pending = new int[]{cands.size()};

        for (final Cand c : cands) {
            final boolean lan = isLanKind(c.kind);
            Thread t = new Thread(() -> {
                try {
                    if (!lan && wanDelayMs > 0) Thread.sleep(wanDelayMs);
                    if (winner[0] != null) return;
                    long s0 = System.currentTimeMillis();
                    String r = probe(c.host, c.port, connectMs);
                    int ms = (int) (System.currentTimeMillis() - s0);
                    attempts.add(new Attempt(c, r, ms));
                    if ("ok".equals(r)) {
                        synchronized (lock) {
                            if (winner[0] == null) {
                                winner[0] = c;
                                lock.notifyAll();
                            }
                        }
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    attempts.add(new Attempt(c, "error", 0));
                } finally {
                    synchronized (lock) {
                        pending[0]--;
                        lock.notifyAll();
                    }
                }
            }, "ocs-reach-" + c.host);
            t.setDaemon(true);
            t.start();
        }

        long deadline = t0 + Math.max(500, budgetMs);
        synchronized (lock) {
            while (winner[0] == null && pending[0] > 0) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) break;
                try {
                    lock.wait(Math.min(left, 50));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        List<Attempt> snapshot;
        synchronized (attempts) {
            snapshot = new ArrayList<>(attempts);
        }
        long elapsed = System.currentTimeMillis() - t0;

        if (winner[0] != null) {
            return new Result(winner[0], elapsed, snapshot, "");
        }

        boolean anyRefused = false, anyOther = false;
        for (Attempt a : snapshot) {
            if ("refused".equals(a.result)) anyRefused = true;
            else if (!"ok".equals(a.result)) anyOther = true;
        }
        String failure = anyRefused && !anyOther ? "refused" : (anyOther ? "timeout" : "mixed");
        return new Result(null, elapsed, snapshot, failure);
    }

    private static boolean isLanKind(String kind) {
        return "lan".equals(kind) || "mdns".equals(kind) || "localhost".equals(kind);
    }

    /** 单次 TCP 探测：能连上 47989 就说明这条路径可用（串流协议本身跑在这上面）。 */
        private static String probe(String host, int port, int connectMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), connectMs);
            return "ok";
        } catch (SocketTimeoutException e) {
            return "timeout";
        } catch (ConnectException e) {
            String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.US);
            // 电脑在、端口没开 → 拒绝连接；这类要单独提示"数据面没启动"
            if (m.contains("refused") || m.contains("拒绝")) return "refused";
            return "unreachable";
        } catch (NoRouteToHostException e) {
            return "unreachable";
        } catch (UnknownHostException e) {
            return "unresolved";
        } catch (Exception e) {
            return "error";
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }
}
