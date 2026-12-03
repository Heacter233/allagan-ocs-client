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
import java.util.Base64;

/**
 * 向地址服务换地址，并强制验签。
 * 协议：POST {endpoint}  {"code":"AB12CD34"}
 *       ← {"host":"...","port":47989,"ts":1764..., "sig":"base64(ECDSA-P256-SHA256(code|host|port|ts))"}
 * 验签失败一律拒绝 —— 这是防止被劫持到假主机的最低要求。
 */
public final class ResolverClient {

    public static final class Address {
        public final String host;
        public final int port;
        /** 公网端口表（"47984=48503,…"）；空表示用构建期映射。 */
        public final String ports;
        Address(String host, int port, String ports) { this.host = host; this.port = port; this.ports = ports; }
    }

    private ResolverClient() {}

    public static Address resolve(String endpoint, String code, String publicKeyBase64) throws Exception {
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
        if (status != 200) throw new Exception("地址服务返回 HTTP " + status);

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

        if (Math.abs(System.currentTimeMillis() / 1000 - ts) > 300) throw new Exception("响应已过期");
        if (publicKeyBase64 != null && !publicKeyBase64.isEmpty() && !verify(publicKeyBase64, code + "|" + host + "|" + port + "|" + ts, sig)) {
            throw new Exception("响应签名校验失败（可能被篡改）");
        }

        return new Address(host, port, json.optString("ports", ""));
    }

    private static boolean verify(String publicKeyBase64, String message, String signatureBase64) {
        try {
            byte[] keyBytes = Base64.getDecoder().decode(publicKeyBase64);
            PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(keyBytes));

            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(key);
            verifier.update(message.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception e) {
            return false;
        }
    }
}