package cn.allagan.ocs;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import android.support.v4.content.FileProvider;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * 安卓端整包更新：拉签名清单 → 验签 → 版本比较 → 下载 APK → 校验 sha256 → 拉起系统安装器。
 *
 * <p>清单与 PC 共用"信封"格式：{ payload: base64(规范化JSON), sig: base64(ECDSA-P256-SHA256) }，
 * 公钥为 PC 更新同一把（server/update-public.txt）。验签失败一律拒绝更新。
 *
 * <p>清单地址：{@link #DEFAULT_SOURCE}/android/manifest.json
 */
public final class AppUpdater {

    /** 更新源（与 PC 相同的中继静态目录）。 */
    private static final String DEFAULT_SOURCE = "http://8.137.207.199:8080/updates";

    /** 更新公钥（ECDSA P-256，SPKI base64）——与 server/update-public.txt 一致。 */
    private static final String UPDATE_PUBKEY =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAExIIIU88WNzfhpqOX3x2jKUMFgcRdk+W7zptzMxRLjEjZ" +
            "dgubJxTwRpN5mR/QaaVPoGfD7qc7CWV1e3ck3MS89A==";

    public interface Callback {
        void onProgress(String message);
        void onResult(boolean ok, String message);
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());

    private AppUpdater() { }

    /** 检查更新；有新版则 download+install，否则回调"已是最新"。 */
    public static void checkAndInstall(Activity activity, Callback cb) {
        new Thread(() -> {
            try {
                report(cb, "正在检查更新…");
                JSONObject body = fetchManifest();

                int remoteCode = body.optInt("versionCode", 0);
                String remoteName = body.optString("versionName", "?");
                String url = body.optString("url", "");
                String sha = body.optString("sha256", "");
                long size = body.optLong("size", 0);

                int localCode = localVersionCode(activity);
                if (remoteCode <= localCode) {
                    report(cb, "已是最新版本（" + localCode + "）");
                    return;
                }

                String notes = body.optString("notes", "");
                String msg = "发现新版本 " + remoteName + "（当前 " + localCode + "）"
                        + (notes.isEmpty() ? "" : "\n\n" + notes);
                final boolean[] go = {false};
                UI.post(() -> new AlertDialog.Builder(activity)
                        .setTitle("更新可用")
                        .setMessage(msg)
                        .setPositiveButton("立即更新", (d, w) -> { go[0] = true; })
                        .setNegativeButton("稍后", (d, w) -> { })
                        .show());
                while (!go[0]) Thread.sleep(300);

                report(cb, "正在下载…");
                File apk = download(activity, DEFAULT_SOURCE + "/android/" + url, sha, size, cb);
                report(cb, "下载完成，正在校验…");

                String got = sha256(apk);
                if (!got.equalsIgnoreCase(sha)) {
                    apk.delete();
                    report(cb, "校验失败：下载的安装包不完整");
                    return;
                }

                report(cb, "准备安装…");
                UI.post(() -> install(activity, apk));
            } catch (Exception e) {
                report(cb, "更新失败：" + e.getMessage());
            }
        }).start();
    }

    // ---------------- 清单与验签 ----------------

    private static JSONObject fetchManifest() throws Exception {
        String text = httpGet(DEFAULT_SOURCE + "/android/manifest.json", null);
        JSONObject env = new JSONObject(text);
        String payloadB64 = env.getString("payload");
        String sigB64 = env.getString("sig");

        Base64.Decoder dec = Base64.getDecoder();
        byte[] payload = dec.decode(payloadB64);
        byte[] sig = dec.decode(sigB64);

        PublicKey key = KeyFactory.getInstance("EC")
                .generatePublic(new X509EncodedKeySpec(dec.decode(UPDATE_PUBKEY)));

        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initVerify(key);
        s.update(payload);
        // 服务端清单由 .NET 的 ECDsa.SignData 签，默认输出 IEEE P1363（r‖s 各 32 字节，共 64）；
        // Java 的 SHA256withECDSA 只认 DER。不做这一步，验签永远失败（真机上就是
        // "清单签名校验失败（可能被篡改）"，其实清单是好的）。
        if (!s.verify(p1363ToDer(sig))) throw new SecurityException("清单签名校验失败（可能被篡改）");

        return new JSONObject(new String(payload, StandardCharsets.UTF_8));
    }

    /** IEEE P1363 (r‖s) → ASN.1 DER；已经是 DER 或长度不是 64 就原样返回。 */
    private static byte[] p1363ToDer(byte[] sig) {
        if (sig == null || sig.length != 64) return sig;
        byte[] r = derInteger(java.util.Arrays.copyOfRange(sig, 0, 32));
        byte[] s = derInteger(java.util.Arrays.copyOfRange(sig, 32, 64));
        int len = 2 + r.length + 2 + s.length;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(0x30);
        if (len < 0x80) {
            out.write(len);
        } else {
            out.write(0x81);
            out.write(len);
        }
        out.write(0x02);
        out.write(r.length);
        out.write(r, 0, r.length);
        out.write(0x02);
        out.write(s.length);
        out.write(s, 0, s.length);
        return out.toByteArray();
    }

    private static byte[] derInteger(byte[] raw) {
        int i = 0;
        while (i < raw.length - 1 && raw[i] == 0) i++;          // 去掉无意义的前导 0
        byte[] v = java.util.Arrays.copyOfRange(raw, i, raw.length);
        if ((v[0] & 0x80) != 0) {                                // 最高位是 1 → 补 0x00，否则会被当成负数
            byte[] v2 = new byte[v.length + 1];
            System.arraycopy(v, 0, v2, 1, v.length);
            return v2;
        }
        return v;
    }

    // ---------------- 下载 ----------------

    private static File download(Activity activity, String url, String sha, long size, Callback cb) throws Exception {
        File dir = new File(activity.getCacheDir(), "updates");
        if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("无法创建缓存目录");
        File out = new File(dir, "app-" + sha.substring(0, Math.min(12, sha.length())) + ".apk");

        long have = out.exists() ? out.length() : 0;
        if (size > 0 && have == size) return out;   // 已完整下载过

        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");

        int code = c.getResponseCode();
        boolean resume = code == 206;
        if (code != 200 && code != 206) throw new IllegalStateException("HTTP " + code);
        if (!resume) have = 0;

        long total = size > 0 ? size : c.getContentLength() + have;
        try (InputStream in = c.getInputStream();
             FileOutputStream fos = new FileOutputStream(out, resume)) {
            byte[] buf = new byte[64 * 1024];
            long done = have;
            int n, lastPct = -1;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                done += n;
                if (total > 0) {
                    int pct = (int) (done * 100 / total);
                    if (pct / 10 != lastPct / 10) {
                        lastPct = pct;
                        report(cb, "正在下载… " + pct + "%");
                    }
                }
            }
        }
        return out;
    }

    private static void install(Activity activity, File apk) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !activity.getPackageManager().canRequestPackageInstalls()) {
                Toast.makeText(activity, "请允许安装未知来源应用后重试", Toast.LENGTH_LONG).show();
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
                return;
            }
            Uri uri = FileProvider.getUriForFile(activity,
                    activity.getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(activity, "拉起安装失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // ---------------- 工具 ----------------

    private static int localVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }

    private static String httpGet(String url, String range) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        if (range != null) c.setRequestProperty("Range", range);
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally { c.disconnect(); }
    }

    private static String sha256(File f) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void report(Callback cb, String msg) {
        if (cb != null) UI.post(() -> cb.onResult(true, msg));
    }
}
