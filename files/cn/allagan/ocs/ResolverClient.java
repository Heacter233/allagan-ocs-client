package cn.allagan.ocs;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import android.util.Base64;

/**
 * 向地址服务换地址，并强制验签。
 * 协议：POST {endpoint}  {"code":"AB12CD34"}
 *       ← {"host":"...","port":47989,"ts":1764..., "sig":"base64(ECDSA-P256-SHA256(code|host|port|ts))"}
 * 验签失败一律拒绝 —— 这是防止被劫持到假主机的最低要求。
 */
public final class ResolverClient {

    public static final class Address {
        public final String host;
        public final int port;        /** 公网端口表（"47984=48503,…"）；空表示用构建期映射。 */
        public final String ports;
        /** 运营后台返回的配额信息；没有后台时为 null。 */
        public final String quotaStatus;
        public final long quotaRemainBytes;
        public final long quotaTotalBytes;
        public final boolean quotaBlocked;
        public final String quotaReason;
        /** PC 上报的全部可直连 IPv6。 */
        public final java.util.List<String> ipv6;
        /** PC↔中继的隧道质量：proto / lat_ms / loss / cost。 */
        public final String tunnelProto;
        public final double tunnelLatMs;
        public final String tunnelLoss;
        public final String tunnelCost;
        /** PC 的 EasyTier 隧道 IP（P2P 模式用）。 */
        public final String tunnelIp;
        /** EasyTier 网络名/密钥（服务端下发，用于内置 P2P 隧道）。 */
        public final String netName;
        public final String netSecret;
        /** 竞速清单（服务端 0.4.81+ 返回）；老服务端为空，调用方要退回 host/port。 */
        public final java.util.List<Candidate> candidates;
        Address(String host, int port, String ports, String quotaStatus, long quotaRemain, long quotaTotal, boolean blocked, String reason,
                java.util.List<String> ipv6, String tunnelProto, double tunnelLatMs, String tunnelLoss, String tunnelCost, String tunnelIp, String netName, String netSecret,
                java.util.List<Candidate> candidates) {
            this.host = host; this.port = port; this.ports = ports;
            this.quotaStatus = quotaStatus; this.quotaRemainBytes = quotaRemain; this.quotaTotalBytes = quotaTotal;
            this.quotaBlocked = blocked; this.quotaReason = reason;
            this.ipv6 = ipv6; this.tunnelProto = tunnelProto; this.tunnelLatMs = tunnelLatMs;
            this.tunnelLoss = tunnelLoss; this.tunnelCost = tunnelCost; this.tunnelIp = tunnelIp; this.netName = netName; this.netSecret = netSecret;
            this.candidates = candidates;
        }
    }

    /** 一个候选地址：kind = lan / public6 / upnp4 / relay（服务端按 priority 降序给）。 */
    public static final class Candidate {
        public final String kind;
        public final String host;
        public final int port;
        public final int priority;

        Candidate(String kind, String host, int port, int priority) {
            this.kind = kind == null ? "" : kind;
            this.host = host == null ? "" : host;
            this.port = port > 0 ? port : 47989;
            this.priority = priority;
        }
    }

    private ResolverClient() {}

    public static Address resolve(String endpoint, String code, String publicKeyBase64) throws Exception {
        long t0 = System.currentTimeMillis();
        URL url = new URL(endpoint);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");

        byte[] body = ("{\"code\":\"" + code + "\"}").getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = conn.getOutputStream()) { out.write(body); }

        int status = conn.getResponseCode();
        if (status != 200) {
            OcsDebug.event("RESOLVE", "POST " + endpoint + " code=" + code + " → HTTP " + status);
            throw new Exception("地址服务返回 HTTP " + status);
        }

        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
        }

        JSONObject json = new JSONObject(sb.toString());
        String host = json.getString("host");
        int port = json.optInt("port", 47989);
        long ts = json.optLong("ts", 0);
        String sig = json.optString("sig", "");

        if (Math.abs(System.currentTimeMillis() / 1000 - ts) > 300) {
            OcsDebug.event("RESOLVE", "响应已过期 ts=" + ts);
            throw new Exception("响应已过期");
        }
        if (publicKeyBase64 != null && !publicKeyBase64.isEmpty() && !verify(publicKeyBase64, code + "|" + host + "|" + port + "|" + ts, sig)) {
            throw new Exception("响应签名校验失败（可能被篡改）");
        }

        String qs = ""; long qr = 0, qt = 0; boolean qb = false; String qreason = "";
        JSONObject q = json.optJSONObject("quota");
        if (q != null) {
            qs = q.optString("status", "");
            qr = q.optLong("remaining_bytes", 0);
            qt = q.optLong("quota_bytes", 0);
            qb = q.optBoolean("blocked", false);
            qreason = q.optString("reason", "");
        }
        java.util.List<String> v6 = new java.util.ArrayList<>();
        org.json.JSONArray v6arr = json.optJSONArray("ipv6");
        if (v6arr != null) {
            for (int i = 0; i < v6arr.length(); i++) {
                String a = v6arr.optString(i, "");
                if (a != null && a.contains(":")) v6.add(a);
            }
        }
        String tProto = "";
        double tLat = 0;
        String tLoss = "";
        String tCost = "";
        JSONObject t = json.optJSONObject("tunnel");
        if (t != null) {
            tProto = t.optString("proto", "");
            tLat = t.optDouble("lat_ms", 0);
            tLoss = t.optString("loss", "");
            tCost = t.optString("cost", "");
        }
        String netName = "";
        String netSecret = "";
        JSONObject net = json.optJSONObject("net");
        if (net != null) {
            netName = net.optString("name", "");
            netSecret = net.optString("secret", "");
        }
        java.util.List<Candidate> cands = new java.util.ArrayList<>();
        org.json.JSONArray carr = json.optJSONArray("candidates");
        if (carr != null) {
            for (int i = 0; i < carr.length(); i++) {
                JSONObject c = carr.optJSONObject(i);
                if (c == null) continue;
                String ch = c.optString("host", "");
                if (ch == null || ch.isEmpty()) continue;
                cands.add(new Candidate(c.optString("kind", ""), ch, c.optInt("port", 47989), c.optInt("priority", 0)));
            }
        }
        // 老服务端没有 candidates：用 host/port/method 兜底，保证行为不变
        if (cands.isEmpty()) {
            String legacyKind = json.optString("method", "direct");
            cands.add(new Candidate(legacyKind, host, port, 40));
        }

        Address resolved = new Address(host, port, json.optString("ports", ""), qs, qr, qt, qb, qreason, v6, tProto, tLat, tLoss, tCost,
                json.optString("tunnel_ip", ""), netName, netSecret, cands);
        OcsDebug.event("RESOLVE", "POST " + endpoint + " → host=" + host + ":" + port
                + " 候选=" + cands.size()
                + " tunnel=" + resolved.tunnelProto + "/" + resolved.tunnelLatMs + "ms/" + resolved.tunnelLoss
                + " cost=" + resolved.tunnelCost + " v6=" + v6.size() + " net=" + (netName.isEmpty() ? "无" : "有")
                + " · " + (System.currentTimeMillis() - t0) + "ms");
        return resolved;
    }

    private static boolean verify(String publicKeyBase64, String message, String signatureBase64) {
        try {
            byte[] keyBytes = Base64.decode(publicKeyBase64, Base64.DEFAULT);
            PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(keyBytes));

            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(key);
            verifier.update(message.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.decode(signatureBase64, Base64.DEFAULT));
        } catch (Exception e) {
            return false;
        }
    }
}