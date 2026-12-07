package cn.allagan.ocs;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.VpnService;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.limelight.AppView;
import com.limelight.binding.PlatformBinding;
import com.limelight.computers.ComputerManagerService;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.http.PairingManager.PairState;
import com.limelight.ui.AppDialog;
import com.limelight.utils.ServerHelper;

/**
 * 设备中间页：显示到这台 PC 的连接方式、中继状态与剩余流量，下方是连接入口。
 * 说明：手机端目前一律经中继服务器转发（手机 → 中继 → PC 隧道），
 * 因此这里显示的是「中继」以及中继的审批/配额状态。
 */
public class DeviceActivity extends Activity {

    private OcsCard card;
    private TextView typeValue;
    private TextView pathValue;
    private TextView tunnelValue;
    private TextView probeButton;
    private FrameLayout connectCard;
    private TextView connectLabel;
    private boolean connecting = false;
    private MagicCircleView magic;
    private String mode = "auto";
    private final java.util.Map<String, TextView> chips = new java.util.HashMap<>();
    private TextView relayValue;
    private TextView quotaValue;
    private TextView serverValue;
    private TextView hint;
    private volatile ResolverClient.Address lastAddr;
    private volatile String chosenMode = "relay";
    private boolean vpnAttempted = false;
    private static final int REQ_VPN = 0xE7;

    private ComputerManagerService.ComputerManagerBinder managerBinder;
    private AlertDialog pairingDialog;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            managerBinder = (ComputerManagerService.ComputerManagerBinder) binder;
        }
        public void onServiceDisconnected(ComponentName name) {
            managerBinder = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String code = getIntent().getStringExtra("code");
        card = OcsCard.findByCode(this, code);
        if (card == null) {
            Toast.makeText(this, "卡片不存在", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        setContentView(buildUi());
        bindService(new Intent(this, ComputerManagerService.class), serviceConnection, BIND_AUTO_CREATE);
        refreshRelayInfo();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 之前返回后仍显示“连接中”的根因：connecting 只在连接时置位，页面回来不复位
        if (connecting) {
            connecting = false;
            if (connectLabel != null) connectLabel.setText("连接");
            if (connectCard != null) connectCard.setAlpha(1f);
            if (magic != null) magic.setConnecting(false);
        }
    }

    @Override
    protected void onDestroy() {
        try { unbindService(serviceConnection); } catch (Exception ignored) { }
        super.onDestroy();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#070A11"));
        root.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView back = new TextView(this);
        back.setText("‹ 返回");
        back.setTextColor(Color.parseColor("#ECD9A3"));
        back.setTextSize(14);
        back.setOnClickListener(v -> finish());
        root.addView(back);

        TextView title = new TextView(this);
        title.setText(card.name == null || card.name.isEmpty() ? card.code : card.name);
        title.setTextColor(Color.parseColor("#DFE7F4"));
        title.setTextSize(22);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setPadding(0, dp(10), 0, dp(2));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("用户码 " + card.code);
        sub.setTextColor(Color.parseColor("#B3C0D3"));
        sub.setTextSize(12);
        root.addView(sub);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#111A2B"), Color.parseColor("#0D1421")});
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.parseColor("#1E2A3C"));
        panel.setBackground(bg);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(16);
        panel.setLayoutParams(plp);
        root.addView(panel);

        typeValue = addRow(panel, "连接方式");
        pathValue = addRow(panel, "当前路径");
        tunnelValue = addRow(panel, "隧道质量");
        relayValue = addRow(panel, "中继状态");
        quotaValue = addRow(panel, "剩余流量");
        serverValue = addRow(panel, "中继服务器");

        probeButton = new TextView(this);
        probeButton.setText("检测直连");
        probeButton.setTextColor(Color.parseColor("#ECD9A3"));
        probeButton.setTextSize(12);
        probeButton.setPadding(0, dp(10), 0, 0);
        probeButton.setOnClickListener(v -> startProbe());

        TextView buttonReport = new TextView(this);
        buttonReport.setText("测试会话上报");
        buttonReport.setTextColor(Color.parseColor("#B3C0D3"));
        buttonReport.setTextSize(12);
        buttonReport.setPadding(0, dp(8), 0, 0);
        buttonReport.setOnClickListener(v -> {
            buttonReport.setEnabled(false);
            new Thread(() -> {
                String r = OcsSession.test(this, 1920, 1080, 60, 15);
                runOnUiThread(() -> {
                    buttonReport.setEnabled(true);
                    toast("上报结果：" + r);
                });
            }).start();
        });
        panel.addView(buttonReport);
        panel.addView(probeButton);

        // 连接模式：自动 / IPv6 / P2P / 中继
        LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(20);
        modes.setLayoutParams(mlp);
        root.addView(modes);

        addChip(modes, "auto", "自动");
        addChip(modes, "v6", "IPv6");
        addChip(modes, "p2p", "P2P");
        addChip(modes, "relay", "中继");
        setMode("auto");

        // 连接入口：正方形卡片占位，后续可放图标
        FrameLayout connect = new FrameLayout(this);
        GradientDrawable cbg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#1E2A3C"), Color.parseColor("#111A2B")});
        cbg.setCornerRadius(dp(22));
        cbg.setStroke(dp(1), Color.parseColor("#4A586F"));
        connect.setBackground(cbg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(150), dp(150));
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        clp.topMargin = dp(28);
        connect.setLayoutParams(clp);

        magic = new MagicCircleView(this);
        connect.addView(magic, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        connectCard = connect;
        TextView connectText = new TextView(this);
        connectLabel = connectText;
        connectText.setText("连接");
        connectText.setTextColor(Color.parseColor("#DFE7F4"));
        connectText.setTextSize(20);
        connectText.setTypeface(null, android.graphics.Typeface.BOLD);
        connectText.setGravity(Gravity.CENTER);
        connect.addView(connectText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        connect.setOnClickListener(v -> { if (magic != null) magic.pulsePress(); if (!connecting) connect(); });
        root.addView(connect);

        hint = new TextView(this);
        hint.setText("首次连接需要在电脑上输入配对 PIN；配对后可直接进入应用列表。");
        hint.setTextColor(Color.parseColor("#B3C0D3"));
        hint.setTextSize(11);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(14), 0, 0);
        root.addView(hint);

        // FF14 混合布局开关（写入虚拟控制器的默认 SharedPreferences）
        android.widget.CheckBox ff14 = new android.widget.CheckBox(this);
        ff14.setText("FF14 混合布局（双摇杆 + 功能键）");
        ff14.setTextColor(Color.parseColor("#B3C0D3"));
        ff14.setTextSize(12);
        ff14.setPadding(0, dp(18), 0, 0);
        ff14.setChecked(android.preference.PreferenceManager
                .getDefaultSharedPreferences(this).getBoolean("ocs_ff14_layout", false));
        ff14.setOnCheckedChangeListener((b, on) -> android.preference.PreferenceManager
                .getDefaultSharedPreferences(this).edit().putBoolean("ocs_ff14_layout", on).apply());
        root.addView(ff14);

        return root;
    }

    private TextView addRow(LinearLayout parent, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(6));

        TextView k = new TextView(this);
        k.setText(label);
        k.setTextColor(Color.parseColor("#B3C0D3"));
        k.setTextSize(12);
        k.setWidth(dp(88));
        row.addView(k);

        TextView v = new TextView(this);
        v.setText("—");
        v.setTextColor(Color.parseColor("#DFE7F4"));
        v.setTextSize(13);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        parent.addView(row);
        return v;
    }

    private void refreshRelayInfo() {
        typeValue.setText("自动（IPv6 优先）");
        serverValue.setText(card.host == null || card.host.isEmpty() ? "未解析" : card.host);
        relayValue.setText("查询中…");
        quotaValue.setText("查询中…");

        new Thread(() -> {
            try {
                ResolverClient.Address addr = ResolverClient.resolve(
                        Config.resolveEndpoint(this), card.code, Config.publicKey());
                card.host = addr.host;
                card.ports = addr.ports;
                OcsCard.upsert(this, card);

                final String relayText;
                if (addr.quotaStatus == null || addr.quotaStatus.isEmpty() || "none".equals(addr.quotaStatus)) {
                    relayText = "未纳入审批（直通）";
                } else if ("active".equals(addr.quotaStatus)) {
                    relayText = "已通过";
                } else if ("pending".equals(addr.quotaStatus)) {
                    relayText = "审批中";
                } else if ("rejected".equals(addr.quotaStatus)) {
                    relayText = "已拒绝" + (addr.quotaReason == null || addr.quotaReason.isEmpty() ? "" : "：" + addr.quotaReason);
                } else if ("banned".equals(addr.quotaStatus)) {
                    relayText = "已封禁";
                } else {
                    relayText = addr.quotaStatus;
                }

                final String quotaText;
                if (addr.quotaBlocked) {
                    quotaText = "今日已用完，明日 00:00 重置";
                } else if (addr.quotaTotalBytes > 0) {
                    quotaText = human(addr.quotaRemainBytes) + " / " + human(addr.quotaTotalBytes);
                } else {
                    quotaText = "不计量";
                }

                lastAddr = addr;
                final String tunnelText = (addr.tunnelProto == null || addr.tunnelProto.isEmpty())
                        ? "未知"
                        : addr.tunnelProto.toUpperCase() + " · " + String.format("%.0f ms", addr.tunnelLatMs)
                          + " · 丢包 " + (addr.tunnelLoss == null || addr.tunnelLoss.isEmpty() ? "?" : addr.tunnelLoss)
                          + (addr.tunnelCost == null || addr.tunnelCost.isEmpty() ? "" : " · " + addr.tunnelCost);

                runOnUiThread(() -> {
                    relayValue.setText(relayText);
                    quotaValue.setText(quotaText);
                    serverValue.setText(card.host);
                    tunnelValue.setText(tunnelText);
                    pathValue.setText("正在检测直连…");
                    startProbe();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    relayValue.setText("查询失败");
                    quotaValue.setText(e.getMessage());
                });
            }
        }).start();
    }

    private void addChip(LinearLayout parent, final String key, String label) {
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(13);
        chip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(v -> setMode(key));
        chips.put(key, chip);
        parent.addView(chip);
    }

    private void setMode(String key) {
        mode = key;
        for (java.util.Map.Entry<String, TextView> e : chips.entrySet()) {
            boolean on = e.getKey().equals(key);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            bg.setColor(Color.parseColor(on ? "#C8A558" : "#111A2B"));
            bg.setStroke(dp(1), Color.parseColor(on ? "#E0B96A" : "#2A3446"));
            e.getValue().setBackground(bg);
            e.getValue().setTextColor(Color.parseColor(on ? "#070A11" : "#B3C0D3"));
        }
        if (typeValue != null) {
            if ("auto".equals(key)) typeValue.setText("自动（IPv6 优先）");
            else if ("v6".equals(key)) typeValue.setText("IPv6 直连（手动）");
            else if ("p2p".equals(key)) typeValue.setText("P2P（内置 EasyTier）");
            else typeValue.setText("中继（手动）");
        }
        startProbe();
    }

    private void setBusy(boolean busy) {
        connecting = busy;
        if (magic != null) magic.setConnecting(busy);
        try {
            if (connectCard != null) connectCard.setEnabled(!busy);
            if (connectLabel != null) {
                connectLabel.setText(busy ? "连接中…" : "连接");
                connectLabel.setAlpha(busy ? 0.55f : 1f);
            }
        } catch (Exception ignored) { }
    }

    private void startProbe() {
        if (probeButton != null) {
            probeButton.setEnabled(false);
            probeButton.setText("检测中…");
        }
        pathValue.setText("正在检测直连…");
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            String v6 = probeIpv6();
            long dt = System.currentTimeMillis() - t0;
            runOnUiThread(() -> {
                if (probeButton != null) {
                    probeButton.setEnabled(true);
                    probeButton.setText("重新检测");
                }
                if (v6 != null) {
                    pathValue.setText("IPv6 直连可用 → " + v6 + "（" + dt + " ms）");
                    if ("auto".equals(mode)) typeValue.setText("自动 → IPv6 直连");
                } else {
                    int n = (lastAddr == null || lastAddr.ipv6 == null) ? 0 : lastAddr.ipv6.size();
                    pathValue.setText(n == 0 ? "无 IPv6 可探测（PC 未上报）" : "IPv6 不可达（已试 " + n + " 个），将走中继");
                }
            });
        }).start();
    }

    /** 先申请 VPN 权限（必要时要用户在系统弹窗点同意），再启动内置 EasyTier，然后重试连接。 */
    private void startVpnThenRetry() {
        try {
            if (EasyTierManager.isRunning()) {
                waitTunnelThenRetry();
                return;
            }
            if (lastAddr == null || lastAddr.netName == null || lastAddr.netName.isEmpty()) {
                toast("服务端没有下发 EasyTier 网络信息，无法内置 P2P");
                return;
            }
            Intent prep = VpnService.prepare(this);
            if (prep != null) {
                startActivityForResult(prep, REQ_VPN);
            } else {
                launchEasyTier();
            }
        } catch (Exception e) {
            toast("启动 VPN 失败：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                launchEasyTier();
            } else {
                toast("未授权 VPN，P2P 不可用");
                pathValue.setText("中继（未授权 VPN）");
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void launchEasyTier() {
        String peers = "tcp://" + lastAddr.host + ":11020";
        int rc = EasyTierManager.start(this, lastAddr.netName, lastAddr.netSecret, peers, "10.126.127.250/24");
        if (rc != EasyTierManager.RESULT_OK) {
            toast("EasyTier 启动失败：" + EasyTierManager.statusText());
            pathValue.setText("中继（EasyTier 启动失败）");
            return;
        }
        waitTunnelThenRetry();
    }

    /** 等隧道就绪（最多 25 秒），然后重新走一次连接流程。 */
    private void waitTunnelThenRetry() {
        new Thread(() -> {
            String target = lastAddr == null ? "" : lastAddr.tunnelIp;
            if (target == null || target.isEmpty()) target = "10.126.127.2";
            boolean ok = false;
            for (int i = 0; i < 25; i++) {
                java.net.Socket s = new java.net.Socket();
                try {
                    s.connect(new java.net.InetSocketAddress(java.net.InetAddress.getByName(target), 47989), 1200);
                    ok = true;
                    break;
                } catch (Exception ignored) {
                } finally {
                    try { s.close(); } catch (Exception ignored) { }
                }
                try { Thread.sleep(1000); } catch (InterruptedException ignored) { }
            }
            final boolean ready = ok;
            runOnUiThread(() -> {
                if (ready) {
                    pathValue.setText("内置 EasyTier 已就绪，正在重连…");
                    connect();
                } else {
                    String diag = "start=" + EasyTierNative.lastStartCode
                            + " fd=" + EasyTierNative.lastFdOk
                            + " err=" + (EasyTierVpnService.lastError == null ? "无" : EasyTierVpnService.lastError)
                            + " (" + EasyTierManager.statusText() + ")";
                    toast("隧道未就绪：" + diag);
                    pathValue.setText("中继（隧道未就绪）");
                }
            });
        }).start();
    }

    /** 通过端口转发真的取到 Sunshine 的 serverinfo，才算隧道可用。 */
    private boolean forwarderReachesSunshine() {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", 14789), 1200);
            s.setSoTimeout(1500);
            java.io.OutputStream out = s.getOutputStream();
            out.write(("GET /serverinfo HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n").getBytes());
            out.flush();
            byte[] buf = new byte[5];
            int n = s.getInputStream().read(buf);
            return n >= 4 && new String(buf, 0, 4).equals("HTTP");
        } catch (Exception e) {
            return false;
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    /** 逐个探测 PC 的 IPv6 地址，返回第一个能连上 47989 的；都不通用 null。 */
    private String probeIpv6() {
        ResolverClient.Address addr = lastAddr;
        if (addr == null || addr.ipv6 == null || addr.ipv6.isEmpty()) return null;

        for (String v6 : addr.ipv6) {
            java.net.Socket s = new java.net.Socket();
            try {
                s.connect(new java.net.InetSocketAddress(java.net.InetAddress.getByName(v6), 47989), 1200);
                return v6;
            } catch (Exception ignored) {
            } finally {
                try { s.close(); } catch (Exception ignored) { }
            }
        }
        return null;
    }
    private void connect() {
        if (connecting) return;
        setBusy(true);
        if (managerBinder == null) {
            Toast.makeText(this, "设备服务还没就绪，稍等一下", Toast.LENGTH_SHORT).show();
            setBusy(false);
            return;
        }
        Toast.makeText(this, "正在连接…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                // 按选择的模式重建上游路由（每次连接都重建，避免沿用上一次的路径）
                final int[][] maps = Config.parseMap(card.ports);
                final int[][] tcpMap = maps != null ? Config.tcpPart(maps) : Config.tcpMap(this);
                final int[][] udpMap = maps != null ? Config.udpPart(maps) : Config.udpMap(this);

                String directV6 = null;
                if ("relay".equals(mode)) {
                    // 强制中继：直接把上游指回服务器
                    LoopbackProxy.get().startRoute(card.localIp, card.host, tcpMap, udpMap);
                    chosenMode = "relay";
                    runOnUiThread(() -> pathValue.setText("中继（手动指定）"));
                } else if ("p2p".equals(mode)) {
                    // 内置 EasyTier：端口转发模式（不需要 VPN 授权）
                    String net = lastAddr == null ? "" : lastAddr.netName;
                    String secret = lastAddr == null ? "" : lastAddr.netSecret;
                    if (!EasyTierNative.loaded || net == null || net.isEmpty()) {
                        LoopbackProxy.get().startRoute(card.localIp, card.host, tcpMap, udpMap);
                        chosenMode = "relay";
                        runOnUiThread(() -> toast("内置 EasyTier 不可用（库未加载或服务端没下发网络），已回退中继"));
                        runOnUiThread(() -> pathValue.setText("中继（内置 EasyTier 不可用）"));
                    } else {
                        runOnUiThread(() -> pathValue.setText("正在启动内置 EasyTier…"));
                        if (OcsDebug.recording()) {
                            EasyTierNative.logToFile(OcsDebug.lastFilePath(getApplicationContext()));
                        }
                        OcsDebug.event("ET", "内置 EasyTier 启动 · net=" + net + " · peer=" + lastAddr.host
                                + ":11020 · " + Config.describeP2p(Config.p2pMode(this)));
                        int rc = EasyTierNative.lastStartCode == 0 ? 0
                                : EasyTierNative.start(net, secret,
                                        "tcp://" + lastAddr.host + ":11020", "", Config.p2pMode(this));
                        OcsDebug.event("ET", "nativeStart rc=" + rc);
                        boolean up = false;
                        for (int i = 0; i < 30 && rc == 0; i++) {
                            if (forwarderReachesSunshine()) {
                                up = true;
                                break;
                            }
                            try { Thread.sleep(1000); } catch (InterruptedException ignored) { }
                        }
                        OcsDebug.event("ET", "端口转发可达=" + up + "（30 秒内探测 47989）");
                        if (up) {
                            int[][] pfTcp = new int[][]{{47984, 14784}, {47989, 14789}, {48010, 14790}};
                            int[][] pfUdp = new int[][]{{47998, 14798}, {47999, 14799}, {48000, 14800}};
                            LoopbackProxy.get().startRoute(card.localIp, "127.0.0.1", pfTcp, pfUdp);
                            chosenMode = "udp";
                            runOnUiThread(() -> pathValue.setText("P2P（内置 EasyTier 端口转发）"));
                        } else {
                            EasyTierNative.nativeStop();
                            LoopbackProxy.get().startRoute(card.localIp, card.host, tcpMap, udpMap);
                            chosenMode = "relay";
                            final int rcF = rc;
                            runOnUiThread(() -> { toast("内置 EasyTier 未就绪（start=" + rcF
                                    + " fd/port 未通），已回退中继"); setBusy(false); });
                            runOnUiThread(() -> pathValue.setText("中继（P2P 未就绪，已回退）"));
                        }
                    }
                } else {
                    directV6 = probeIpv6();
                    if (directV6 == null && "v6".equals(mode)) {
                        ResolverClient.Address a = lastAddr;
                        if (a == null || a.ipv6 == null || a.ipv6.isEmpty()) {
                            runOnUiThread(() -> toast("PC 没有上报 IPv6 地址，无法手动直连"));
                            return;
                        }
                        // 手动模式：探测不通也按第一个地址硬连一次
                        directV6 = a.ipv6.get(0);
                    }
                    if (directV6 != null) {
                        LoopbackProxy.get().startRoute(card.localIp, directV6, tcpMap, udpMap);
                        chosenMode = "ipv6";
                        final String v6 = directV6;
                        runOnUiThread(() -> pathValue.setText("IPv6 直连 → " + v6));
                    } else {
                        LoopbackProxy.get().startRoute(card.localIp, card.host, tcpMap, udpMap);
                        chosenMode = "relay";
                        runOnUiThread(() -> pathValue.setText("中继（IPv6 不可达）"));
                    }
                }
                final String chosenV6 = directV6;
                ComputerDetails probe = new ComputerDetails();
                probe.manualAddress = new ComputerDetails.AddressTuple(card.localIp, 47989);
                boolean ok = managerBinder.addComputerBlocking(probe);
                if (!ok && chosenV6 != null) {
                    // 直连握手失败（可能 47984 被防火墙拦）→ 回落中继再试一次
                    LoopbackProxy.get().startRoute(card.localIp, card.host, tcpMap, udpMap);
                    runOnUiThread(() -> pathValue.setText("中继（IPv6 握手失败，已回退）"));
                    ok = managerBinder.addComputerBlocking(probe);
                }
                if (!ok) {
                    runOnUiThread(() -> { Toast.makeText(this, "添加失败：连不上 " + card.localIp + " 代理", Toast.LENGTH_LONG).show(); setBusy(false); });
                    return;
                }
                ComputerDetails details = managerBinder.getComputer(probe.uuid);
                if (details == null) {
                    runOnUiThread(() -> { Toast.makeText(this, "设备未登记，请重试", Toast.LENGTH_LONG).show(); setBusy(false); });
                    return;
                }
                if (details.pairState == PairState.PAIRED) {
                    openAppList(details.uuid);
                } else {
                    doPair(details);
                }
            } catch (Exception e) {
                runOnUiThread(() -> { Toast.makeText(this, "连接失败：" + e.getMessage(), Toast.LENGTH_LONG).show(); setBusy(false); });
            }
        }).start();
    }

    private void doPair(ComputerDetails computer) {
        new Thread(() -> {
            try {
                NvHTTP http = new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer),
                        computer.httpsPort, managerBinder.getUniqueId(), computer.serverCert,
                        PlatformBinding.getCryptoProvider(this));
                if (http.getPairState() == PairState.PAIRED) {
                    openAppList(computer.uuid);
                    return;
                }

                final String pin = PairingManager.generatePinString();
                runOnUiThread(() -> pairingDialog = AppDialog.showMessage(this, "配对电脑",
                        "请在这台电脑的 Sunshine 里输入下面的 PIN：\n\n" + pin,
                        "关闭", null, "知道了", null, false));

                PairingManager pm = http.getPairingManager();
                PairState state = pm.pair(http.getServerInfo(true), pin);
                runOnUiThread(() -> {
                    if (pairingDialog != null) { pairingDialog.dismiss(); pairingDialog = null; }
                });

                if (state == PairState.PAIRED) {
                    ComputerDetails d = managerBinder.getComputer(computer.uuid);
                    if (d != null) d.serverCert = pm.getPairedCert();
                    managerBinder.invalidateStateForComputer(computer.uuid);
                    openAppList(computer.uuid);
                } else {
                    runOnUiThread(() -> { Toast.makeText(this, "配对失败：" + state, Toast.LENGTH_LONG).show(); setBusy(false); });
                }
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (pairingDialog != null) { pairingDialog.dismiss(); pairingDialog = null; }
                    Toast.makeText(this, "配对出错：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    setBusy(false);
                });
            }
        }).start();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private void openAppList(String uuid) {
        OcsSession.remember(this, card.code, effectiveMode());
        runOnUiThread(() -> {
            Intent i = new Intent(this, AppView.class);
            i.putExtra(AppView.UUID_EXTRA, uuid);
            startActivity(i);
        });
    }

    /** 实际生效的模式（用于会话上报）。 */
    private String effectiveMode() {
        return chosenMode == null ? "relay" : chosenMode;
    }

    private static String human(long bytes) {
        if (bytes <= 0) return "0 B";
        String[] u = {"B", "KB", "MB", "GB", "TB"};
        int i = 0;
        double v = bytes;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format("%.1f %s", v, u[i]);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
