package cn.allagan.ocs;

import android.content.Context;
import android.content.SharedPreferences;

/** 端点与公钥的取值优先级：设置 > 构筑者预制（BuildConfig）> 无。 */
public final class Config {

    private Config() {}

    public static String userEndpoint(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("ocs", Context.MODE_PRIVATE);
        String value = prefs.getString("endpoint", "");
        return value == null ? "" : value.trim();
    }

    public static String resolveEndpoint(Context ctx) {
        String user = userEndpoint(ctx);
        if (!user.isEmpty()) return user;
        String built = com.limelight.BuildConfig.OCS_ENDPOINT;
        return (built == null || built.trim().isEmpty()) ? null : built.trim();
    }

    /** 内核端口 → 中继公网端口（"47984=48503,47989=25982,48010=39079"）。没有配置返回 null。 */
    public static int[][] tcpMap(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("ocs", Context.MODE_PRIVATE);
        String raw = prefs.getString("tcp_map", "");
        if (raw == null || raw.trim().isEmpty()) {
            raw = com.limelight.BuildConfig.OCS_TCP_MAP;
        }
        if (raw == null || raw.trim().isEmpty()) return null;
        int[] kernel = {47984, 47989, 48010};
        String[] parts = raw.split(",");
        java.util.List<int[]> list = new java.util.ArrayList<>();
        for (int i = 0; i < parts.length && i < kernel.length; i++) {
            String[] kv = parts[i].split("=");
            try {
                int pub = Integer.parseInt((kv.length > 1 ? kv[1] : kv[0]).trim());
                list.add(new int[]{kernel[i], pub});
            } catch (Exception ignored) {
            }
        }
        return list.isEmpty() ? null : list.toArray(new int[0][]);
    }

    public static String publicKey() {
        return com.limelight.BuildConfig.OCS_PUBKEY == null ? "" : com.limelight.BuildConfig.OCS_PUBKEY.trim();
    }

    /** 给用户看的一句话：这个地址是哪来的。 */
    public static String describe(Context ctx) {
        String user = userEndpoint(ctx);
        if (!user.isEmpty()) return user;
        String built = resolveEndpoint(ctx);
        return built == null ? "未配置" : "构筑者已预制链接";
    }
    /** 内核 UDP 端口 → 中继公网端口（"47998=39285,47999=33634,48000=64105"）。 */
    public static int[][] udpMap(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("ocs", Context.MODE_PRIVATE);
        String raw = prefs.getString("udp_map", "");
        if (raw == null || raw.trim().isEmpty()) {
            raw = com.limelight.BuildConfig.OCS_UDP_MAP;
        }
        if (raw == null || raw.trim().isEmpty()) return null;
        int[] kernel = {47998, 47999, 48000};
        String[] parts = raw.split(",");
        java.util.List<int[]> list = new java.util.ArrayList<>();
        for (int i = 0; i < parts.length && i < kernel.length; i++) {
            String[] kv = parts[i].split("=");
            try {
                int pub = Integer.parseInt((kv.length > 1 ? kv[1] : kv[0]).trim());
                list.add(new int[]{kernel[i], pub});
            } catch (Exception ignored) {
            }
        }
        return list.isEmpty() ? null : list.toArray(new int[0][]);
    }
    /** 内核端口固定顺序：TCP 三条 + UDP 三条。 */
    public static final int[] KERNEL_PORTS = {47984, 47989, 48010, 47998, 47999, 48000};

    /** 解析服务端下发的端口表（"47984=48503,…"）；缺项按恒等处理。没有则返回 null。 */
    public static int[][] parseMap(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        int[] kernel = KERNEL_PORTS;
        int[][] out = new int[kernel.length][];
        for (int i = 0; i < kernel.length; i++) out[i] = new int[]{kernel[i], kernel[i]};

        boolean any = false;
        for (String part : raw.split(",")) {
            String[] kv = part.split("=");
            if (kv.length == 0) continue;
            try {
                int k = Integer.parseInt(kv[0].trim());
                int pub = Integer.parseInt((kv.length > 1 ? kv[1] : kv[0]).trim());
                for (int i = 0; i < kernel.length; i++) {
                    if (kernel[i] == k) {
                        out[i] = new int[]{k, pub};
                        any = true;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return any ? out : null;
    }

    /** 取前三条（TCP），没有则返回 null。 */
    public static int[][] tcpPart(int[][] all) {
        return all == null ? null : new int[][]{all[0], all[1], all[2]};
    }

    /** 取后三条（UDP），没有则返回 null。 */
    public static int[][] udpPart(int[][] all) {
        return all == null ? null : new int[][]{all[3], all[4], all[5]};
    }
}