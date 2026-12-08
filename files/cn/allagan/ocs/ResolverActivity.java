package cn.allagan.ocs;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.limelight.PcView;

/**
 * 亚拉戈远程控制终端 · 解析外壳
 *
 * 只做三件事：收用户码 → 向地址服务换 host:port → 交给原内核界面（PcView）。
 * 串流协议、配对、编解码全部沿用上游，不做任何改动。
 */
public class ResolverActivity extends Activity {

    public static final String EXTRA_HOST = "cn.allagan.ocs.EXTRA_HOST";

    private String lastQuotaStatus = "";
    private String lastQuotaReason = "";
    private long lastQuotaRemain = 0;
    private long lastQuotaTotal = 0;
    private boolean lastQuotaBlocked = false;

    private static String human(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(java.util.Locale.US, "%.2f GB", bytes / 1024.0 / 1024 / 1024);
        if (bytes >= 1024L * 1024) return String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024);
        if (bytes >= 1024) return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0);
        return bytes + " B";
    }

    private void showFatal(String message) {
        if (isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && isDestroyed())) return;
        status.setText(message);
        new android.app.AlertDialog.Builder(this)
                .setTitle("无法连接")
                .setMessage(message)
                .setPositiveButton("知道了", (d, w) -> { })
                .show();
    }

    private EditText codeInput;
    private TextView status;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        prefs = getSharedPreferences("ocs", MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(48), dp(24), dp(24));
        root.setBackgroundColor(Color.parseColor("#DFE7F4"));

        TextView title = new TextView(this);
        title.setText("亚拉戈远程控制终端");
        title.setTextSize(22);
        title.setTextColor(Color.parseColor("#0D1421"));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("输入电脑上显示的用户码（8 位）");
        sub.setTextSize(13);
        sub.setTextColor(Color.parseColor("#5F7089"));
        sub.setPadding(0, dp(6), 0, dp(18));
        root.addView(sub);

        codeInput = new EditText(this);
        codeInput.setHint("例如 A75AN6BF");
        codeInput.setSingleLine(true);
        codeInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        codeInput.setGravity(Gravity.CENTER);
        codeInput.setTextSize(22);
        codeInput.setText(prefs.getString("last_code", ""));
        root.addView(codeInput);

        Button connect = new Button(this);
        connect.setText("连接");
        connect.setTextSize(16);
        connect.setOnClickListener(v -> onConnect());
        root.addView(connect);

        Button manual = new Button(this);
        manual.setText("手动添加主机 / 设置");
        manual.setOnClickListener(v -> showMenu());
        root.addView(manual);

        status = new TextView(this);
        status.setTextSize(12);
        status.setTextColor(Color.parseColor("#C96354"));
        status.setPadding(0, dp(12), 0, 0);
        root.addView(status);

        TextView notice = new TextView(this);
        notice.setTextSize(11);
        notice.setTextColor(Color.parseColor("#8494AB"));
        notice.setPadding(0, dp(16), 0, 0);
        notice.setText("基于 Moonlight / 阿西西 修改 · GPL-3.0 · 非官方版本\n"
                + "上游源码：github.com/Axixi2233/moonlight-android");
        // 隐藏入口：连点这段说明 7 次进 DEBUG 面板（普通用户不会误触）
        notice.setOnClickListener(new View.OnClickListener() {
            private int taps = 0;
            private long last = 0L;

            @Override
            public void onClick(View v) {
                long now = System.currentTimeMillis();
                if (now - last > 1500L) taps = 0;
                last = now;
                if (++taps < 7) return;
                taps = 0;
                Toast.makeText(ResolverActivity.this, "进入 DEBUG 面板", Toast.LENGTH_SHORT).show();
                startActivity(new Intent(ResolverActivity.this, OcsDebugActivity.class));
            }
        });
        root.addView(notice);

        setContentView(root);

        // DEBUG 开关打开时，进 App 就开始记录（不用每次手动点）
        if (OcsDebug.enabled(this) && !OcsDebug.recording()) {
            OcsDebug.start(this, "app-launch");
        }
    }

    private static final int MDNS_TIMEOUT_MS = 1500;

    private void onConnect() {
        String code = codeInput.getText().toString().trim().toUpperCase();
        if (code.length() < 6) {
            status.setText("用户码至少 6 位");
            return;
        }
        prefs.edit().putString("last_code", code).apply();
        status.setText("正在解析…");

        final String endpoint = Config.resolveEndpoint(this);
        final String publicKey = Config.publicKey();
        final android.content.Context appCtx = getApplicationContext();

        // mDNS 与地址解析同时开跑：同一 WiFi 时不给服务器拖慢首连（服务器慢/不可达也能连上）
        final java.util.List<LanDiscovery.Host> mdns = java.util.Collections.synchronizedList(new java.util.ArrayList<LanDiscovery.Host>());
        final java.util.concurrent.CountDownLatch mdnsDone = new java.util.concurrent.CountDownLatch(1);
        LanDiscovery.discover(appCtx, MDNS_TIMEOUT_MS, hosts -> {
            if (hosts != null && !hosts.isEmpty()) mdns.addAll(hosts);
            mdnsDone.countDown();
        });

        new Thread(() -> {
            ResolverClient.Address addr = null;
            String resolveError = null;
            if (endpoint == null || endpoint.isEmpty()) {
                resolveError = "没有配置地址服务";
            } else {
                try {
                    addr = ResolverClient.resolve(endpoint, code, publicKey);
                } catch (Exception e) {
                    resolveError = e.getMessage();
                }
            }

            // 1) 地址服务给的候选竞速：局域网先跑，其余 250ms 后并行
            java.util.List<Reach.Cand> cands = new java.util.ArrayList<>();
            if (addr != null && addr.candidates != null) {
                for (ResolverClient.Candidate c : addr.candidates) {
                    cands.add(new Reach.Cand(c.kind, c.host, c.port, c.priority));
                }
            }
            Reach.Result r = cands.isEmpty() ? null : Reach.race(cands, 250, 1500, 4500);

            // 2) 全都不通 → 等 mDNS 结果，同一 WiFi 直接零配置连
            boolean usedMdns = false;
            if (r == null || !r.ok()) {
                try { mdnsDone.await(1200, java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (InterruptedException ignored) { }
                java.util.List<Reach.Cand> lan = new java.util.ArrayList<>();
                synchronized (mdns) {
                    for (LanDiscovery.Host h : mdns) lan.add(new Reach.Cand("mdns", h.host, h.port, 95));
                }
                if (!lan.isEmpty()) {
                    usedMdns = true;
                    r = Reach.race(lan, 0, 1200, 2500);
                }
            }

            final ResolverClient.Address fAddr = addr;
            final String fErr = resolveError;
            final Reach.Result fResult = r;
            final boolean fMdns = usedMdns;
            runOnUiThread(() -> onRaceDone(code, fAddr, fErr, fResult, fMdns));
        }, "ocs-connect").start();
    }

    private void onRaceDone(String code, ResolverClient.Address addr, String resolveError, Reach.Result r, boolean usedMdns) {
        if (addr != null) {
            lastQuotaStatus = addr.quotaStatus;
            lastQuotaReason = addr.quotaReason;
            lastQuotaRemain = addr.quotaRemainBytes;
            lastQuotaTotal = addr.quotaTotalBytes;
            lastQuotaBlocked = addr.quotaBlocked;
        }

        if (r != null && r.ok()) {
            OcsDebug.event("CONNECT", "采用 " + r.winner.label() + " " + r.winner.host + ":" + r.winner.port
                    + "（" + r.elapsedMs + "ms" + (usedMdns ? "，mDNS 兜底" : "") + "） · " + r.attemptsText());
            openPc(r.winner.host, r.winner.port, code, addr != null ? addr.ports : "");
            return;
        }

        // 失败：把线索拼成能行动的话，别只说"连接失败"
        StringBuilder sb = new StringBuilder();
        if (resolveError != null) sb.append("地址服务：").append(resolveError).append('\n');
        if (r != null && !r.attempts.isEmpty()) sb.append("探测：").append(r.attemptsText()).append('\n');
        if (usedMdns) sb.append("（已试过同一 WiFi 下的 mDNS 发现）\n");
        sb.append(r == null ? "没有可用的连接地址。" : r.message());
        OcsDebug.event("CONNECT", "失败 resolveErr=" + resolveError + " mdns=" + usedMdns + " · "
                + (r == null ? "无候选" : r.attemptsText()));
        showFatal(sb.toString());
    }

    private void openPc(String host, int port, String code, String ports) {
        // 运营后台的配额/封禁状态（没有后台时 quotaStatus 为空，直接跳过）
        String qs = lastQuotaStatus;
        if (qs != null && qs.length() > 0 && !"active".equals(qs) && !"none".equals(qs)) {
            String msg;
            if ("banned".equals(qs)) msg = "该中继账号已被管理员封禁";
            else if ("rejected".equals(qs)) msg = "申请被拒绝：" + (lastQuotaReason == null || lastQuotaReason.isEmpty() ? "无理由" : lastQuotaReason);
            else if ("pending".equals(qs)) msg = "申请还在审批中，请稍后";
            else msg = "当前状态不可用：" + qs;
            showFatal(msg);
            return;
        }
        if (lastQuotaBlocked) {
            showFatal("今日中继流量已用完，明日 00:00 重置");
            return;
        }
        String quotaLine = "";
        if (lastQuotaTotal > 0) {
            quotaLine = "剩余 " + human(lastQuotaRemain) + " / " + human(lastQuotaTotal);
        }
        status.setText("已解析 " + host + ":" + port + "，正在打开…" + (lastQuotaTotal > 0 ? "（剩余 " + human(lastQuotaRemain) + "）" : ""));

        // 如果配置了「公网端口 ≠ 内核端口」，就在本机起回环代理，内核改连 127.0.0.2
        int[][] serverMap = Config.parseMap(ports);
        int[][] tcpMap = serverMap != null ? Config.tcpPart(serverMap) : Config.tcpMap(this);
        int[][] udpMap = serverMap != null ? Config.udpPart(serverMap) : Config.udpMap(this);

        // 保存成卡片：同一用户码复用同一个 127.0.0.N
        OcsCard card = new OcsCard();
        card.code = code;
        card.name = code;
        card.host = host;
        card.ports = ports;
        card.lastSeen = System.currentTimeMillis();
        OcsCard saved = OcsCard.upsert(this, card);

        try {
            LoopbackProxy.get().startRoute(saved.localIp, host, tcpMap, udpMap);
        } catch (Exception e) {
            status.setText("端口代理启动失败：" + e.getMessage());
            Toast.makeText(this, "端口代理启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }

        Toast.makeText(this, "已保存卡片 " + code + (quotaLine.isEmpty() ? "" : "（" + quotaLine + "）"), Toast.LENGTH_LONG).show();
        Intent intent = new Intent(this, CardsActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
        finish();
    }

    private void showMenu() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("设置");
        builder.setItems(new String[]{
                "配置地址服务",
                "手动添加主机（原界面）",
                "打开内置设置"
        }, (dialog, which) -> {
            if (which == 0) editEndpoint();
            else if (which == 1) startActivity(new Intent(this, com.limelight.preferences.AddComputerManually.class));
            else startActivity(new Intent(this, com.limelight.preferences.StreamSettings.class));
        });
        builder.show();
    }

    private void editEndpoint() {
        EditText input = new EditText(this);
        input.setHint("https://api.example.com/resolve");
        input.setText(prefs.getString("endpoint", ""));
        new AlertDialog.Builder(this)
                .setTitle("地址服务")
                .setView(input)
                .setPositiveButton("保存", (d, w) -> {
                    prefs.edit().putString("endpoint", input.getText().toString().trim()).apply();
                    status.setText("已保存地址服务：" + Config.describe(this));
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }
}