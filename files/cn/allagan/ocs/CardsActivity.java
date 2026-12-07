package cn.allagan.ocs;

import android.app.Activity;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.IBinder;
import com.limelight.AppView;
import com.limelight.computers.ComputerManagerService;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.http.PairingManager.PairState;
import com.limelight.binding.PlatformBinding;
import com.limelight.utils.ServerHelper;
import com.limelight.ui.AppDialog;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 首页：用户码卡片列表。
 * 每张卡 = 一台 PC；点击后先刷新地址与端口，再进配对/应用列表。
 */
public class CardsActivity extends Activity {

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

    private LinearLayout list;
    private TextView empty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        bindService(new Intent(this, ComputerManagerService.class), serviceConnection, BIND_AUTO_CREATE);
        renderCards();

        // DEBUG 开关打开时，进 App 就开始记录
        if (OcsDebug.enabled(this) && !OcsDebug.recording()) {
            OcsDebug.start(this, "app-launch");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderCards();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#070A11"));
        root.setPadding(dp(16), dp(18), dp(16), dp(16));

        TextView title = new TextView(this);
        title.setText("亚拉戈远程控制终端");
        title.setTextColor(Color.parseColor("#DFE7F4"));
        title.setTextSize(20);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        // 隐藏入口：连点标题 7 次进 DEBUG 面板（首屏就是电脑卡片，不再挡一道解析页）
        title.setOnClickListener(new View.OnClickListener() {
            private int taps = 0;
            private long last = 0L;

            @Override
            public void onClick(View v) {
                long now = System.currentTimeMillis();
                if (now - last > 1500L) taps = 0;
                last = now;
                if (++taps < 7) return;
                taps = 0;
                Toast.makeText(CardsActivity.this, "进入 DEBUG 面板", Toast.LENGTH_SHORT).show();
                startActivity(new Intent(CardsActivity.this, OcsDebugActivity.class));
            }
        });
        root.addView(title);

        TextView notice = new TextView(this);
        notice.setText("基于 Moonlight 开源项目（GPL-3.0）");
        notice.setTextColor(Color.parseColor("#ECD9A3"));
        notice.setTextSize(10);
        root.addView(notice);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sp.topMargin = dp(12);
        scroll.setLayoutParams(sp);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        root.addView(scroll);

        empty = new TextView(this);
        empty.setText("还没有电脑。点下面的「添加电脑」输入用户码。");
        empty.setTextColor(Color.parseColor("#B3C0D3"));
        empty.setTextSize(13);
        empty.setPadding(0, dp(20), 0, 0);
        list.addView(empty);

        TextView add = new TextView(this);
        add.setText("＋  添加电脑（输入用户码）");
        add.setTextSize(14.5f);
        add.setGravity(android.view.Gravity.CENTER);
        add.setTextColor(Color.parseColor("#ECD9A3"));
        GradientDrawable addBg = new GradientDrawable();
        addBg.setColor(Color.parseColor("#141C2B"));
        addBg.setCornerRadius(dp(12));
        addBg.setStroke(dp(1), Color.parseColor("#C8A558"));
        add.setBackground(addBg);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        ap.topMargin = dp(12);
        add.setLayoutParams(ap);
        add.setOnClickListener(v -> startActivity(new Intent(this, ResolverActivity.class)));
        root.addView(add);

        TextView tip = new TextView(this);
        tip.setText("长按卡片可删除。每张卡对应一个用户码。");
        tip.setTextColor(Color.parseColor("#B3C0D3"));
        tip.setTextSize(11);
        tip.setPadding(0, dp(8), 0, 0);
        root.addView(tip);

        // FF14 混合布局开关（首屏也能开，省得先进详情页）
        android.widget.CheckBox ff14 = new android.widget.CheckBox(this);
        ff14.setText("FF14 混合布局（双摇杆 + 功能键）");
        ff14.setTextColor(Color.parseColor("#B3C0D3"));
        ff14.setTextSize(12);
        ff14.setPadding(0, dp(6), 0, 0);
        ff14.setChecked(android.preference.PreferenceManager
                .getDefaultSharedPreferences(this).getBoolean("ocs_ff14_layout", false));
        ff14.setOnCheckedChangeListener((b, on) -> android.preference.PreferenceManager
                .getDefaultSharedPreferences(this).edit().putBoolean("ocs_ff14_layout", on).apply());
        root.addView(ff14);

        android.widget.TextView checkUpd = new android.widget.TextView(this);
        checkUpd.setText("检查更新");
        checkUpd.setTextColor(Color.parseColor("#C8A558"));
        checkUpd.setTextSize(12);
        checkUpd.setPadding(0, dp(10), 0, dp(4));
        checkUpd.setOnClickListener(v -> AppUpdater.checkAndInstall(this, new AppUpdater.Callback() {
            @Override public void onProgress(String message) { }
            @Override public void onResult(boolean ok, String message) {
                runOnUiThread(() -> android.widget.Toast.makeText(CardsActivity.this, message, android.widget.Toast.LENGTH_SHORT).show());
            }
        }));
        root.addView(checkUpd);

        return root;
    }

    private void renderCards() {
        list.removeAllViews();
        List<OcsCard> cards = OcsCard.load(this);
        if (cards.isEmpty()) {
            list.addView(empty);
            return;
        }
        for (OcsCard card : cards) {
            list.addView(buildCard(card));
        }
    }

    private View buildCard(OcsCard card) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));

        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#111A2B"), Color.parseColor("#0D1421")});
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.parseColor("#1E2A3C"));
        box.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        box.setLayoutParams(lp);

        TextView name = new TextView(this);
        name.setText(card.name == null || card.name.isEmpty() ? card.code : card.name);
        name.setTextColor(Color.parseColor("#DFE7F4"));
        name.setTextSize(16);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        box.addView(name);

        TextView sub = new TextView(this);
        sub.setText("用户码 " + card.code + " · " + card.host);
        sub.setTextColor(Color.parseColor("#B3C0D3"));
        sub.setTextSize(12);
        sub.setPadding(0, dp(4), 0, 0);
        box.addView(sub);

        // 主操作：实心薄荷绿按钮（触控 46dp，黑底上最跳）
        TextView act = new TextView(this);
        act.setText("连接");
        act.setTextSize(14.5f);
        act.setGravity(android.view.Gravity.CENTER);
        act.setTextColor(Color.parseColor("#ECD9A3"));
        act.setTypeface(null, android.graphics.Typeface.BOLD);
        GradientDrawable actBg = new GradientDrawable();
        actBg.setColor(Color.parseColor("#141C2B"));
        actBg.setCornerRadius(dp(12));
        actBg.setStroke(dp(1), Color.parseColor("#C8A558"));
        act.setBackground(actBg);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        actLp.topMargin = dp(14);
        act.setLayoutParams(actLp);
        act.setOnClickListener(v -> openCard(card));
        box.addView(act);

        box.setOnClickListener(v -> openCard(card));
        box.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle("删除卡片")
                    .setMessage("确定删除 " + card.code + " 吗？")
                    .setNeutralButton("诊断连接", (d, w) -> diagnose(card))
                    .setPositiveButton("删除", (d, w) -> {
                        LoopbackProxy.get().stopRoute(card.localIp);
                        // 顺带让服务端解绑这个用户码：只删本地会让服务器一直留着旧机记录
                        OcsSession.reportUnbind(this, card.code);
                        OcsCard.remove(this, card.code);
                        renderCards();
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return true;
        });
        return box;
    }

    private void openCard(OcsCard card) {
        Toast.makeText(this, "正在解析 " + card.code + "…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                final ResolverClient.Address addr = ResolverClient.resolve(
                        Config.resolveEndpoint(this), card.code, Config.publicKey());

                if (addr.quotaBlocked) {
                    runOnUiThread(() -> toast("今日中继流量已用完，明日 00:00 重置"));
                    return;
                }
                if (addr.quotaStatus != null && addr.quotaStatus.length() > 0
                        && !"active".equals(addr.quotaStatus) && !"none".equals(addr.quotaStatus)) {
                    String msg = "banned".equals(addr.quotaStatus) ? "该中继账号已被封禁"
                            : "rejected".equals(addr.quotaStatus) ? "申请被拒绝：" + addr.quotaReason
                            : "pending".equals(addr.quotaStatus) ? "申请还在审批中" : "当前状态不可用";
                    runOnUiThread(() -> toast(msg));
                    return;
                }

                card.host = addr.host;
                card.ports = addr.ports;
                card.lastSeen = System.currentTimeMillis();
                OcsCard.upsert(this, card);

                int[][] fromServer = Config.parseMap(addr.ports);
                int[][] tcpMap = fromServer != null ? Config.tcpPart(fromServer) : Config.tcpMap(this);
                int[][] udpMap = fromServer != null ? Config.udpPart(fromServer) : Config.udpMap(this);
                LoopbackProxy.get().startRoute(card.localIp, addr.host, tcpMap, udpMap);

                runOnUiThread(() -> {
                    Intent i = new Intent(this, DeviceActivity.class);
                    i.putExtra("code", card.code);
                    startActivity(i);
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("解析失败：" + e.getMessage()));
            }
        }).start();
    }

    /** 卡片点击：确保设备在库里，已配对直接进应用列表，未配对就弹 PIN。 */
    private void connect(OcsCard card) {
        if (managerBinder == null) {
            toast("设备服务还没就绪，稍等一下再点");
            return;
        }
        toast("正在连接 " + card.code + "…");
        new Thread(() -> {
            try {
                ComputerDetails probe = new ComputerDetails();
                probe.manualAddress = new ComputerDetails.AddressTuple(card.localIp, 47989);
                boolean ok = managerBinder.addComputerBlocking(probe);
                if (!ok) {
                    runOnUiThread(() -> toast("添加失败：连不上 127.0.0.2 代理"));
                    return;
                }

                ComputerDetails details = managerBinder.getComputer(probe.uuid);
                if (details == null) {
                    runOnUiThread(() -> toast("设备未登记，请重试"));
                    return;
                }
                if (details.pairState == PairState.PAIRED) {
                    openAppList(details.uuid);
                } else {
                    doPair(details);
                }
            } catch (Exception e) {
                runOnUiThread(() -> toast("连接失败：" + e.getMessage()));
            }
        }).start();
    }

    private void doPair(ComputerDetails computer) {
        runOnUiThread(() -> toast("开始配对，请在电脑上确认 PIN"));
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
                runOnUiThread(() -> {
                    pairingDialog = AppDialog.showMessage(this, "配对电脑",
                            "请在这台电脑的 Sunshine 里输入下面的 PIN：\n\n" + pin,
                            "关闭", null, "知道了", null, false);
                });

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
                    runOnUiThread(() -> toast("配对失败：" + state));
                }
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (pairingDialog != null) { pairingDialog.dismiss(); pairingDialog = null; }
                    toast("配对出错：" + e.getMessage());
                });
            }
        }).start();
    }

    private void openAppList(String uuid) {
        runOnUiThread(() -> {
            Intent i = new Intent(this, AppView.class);
            i.putExtra(AppView.UUID_EXTRA, uuid);
            startActivity(i);
        });
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }


    private void diagnose(OcsCard card) {
        Toast.makeText(this, "诊断中…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            sb.append("卡片：").append(card.code).append('\n');

            // 诊断前先重新解析并重建路由，保证看到的是最新端口表
            try {
                ResolverClient.Address addr = ResolverClient.resolve(
                        Config.resolveEndpoint(this), card.code, Config.publicKey());
                card.host = addr.host;
                card.ports = addr.ports;
                OcsCard.upsert(this, card);
                int[][] fromServer = Config.parseMap(addr.ports);
                LoopbackProxy.get().startRoute(card.localIp, addr.host,
                        fromServer != null ? Config.tcpPart(fromServer) : Config.tcpMap(this),
                        fromServer != null ? Config.udpPart(fromServer) : Config.udpMap(this));
            } catch (Exception e) {
                sb.append("重新解析失败：").append(e.getMessage()).append('\n');
            }

            sb.append("代理：").append(LoopbackProxy.get().describe()).append("\n\n");

            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(card.localIp, 47989), 4000);
                s.getOutputStream().write("GET /serverinfo HTTP/1.0\r\nHost: probe\r\n\r\n".getBytes());
                byte[] b = new byte[256];
                int n = s.getInputStream().read(b);
                String line = n > 0 ? new String(b, 0, n).split("\r\n")[0] : "空响应";
                sb.append("HTTP 47989：").append(line).append('\n');
            } catch (Exception e) {
                sb.append("HTTP 47989：失败 ").append(e).append('\n');
            }

            try {
                javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
                ctx.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
                    public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) { }
                    public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) { }
                    public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
                }}, null);
                try (java.net.Socket raw = new java.net.Socket()) {
                    raw.connect(new java.net.InetSocketAddress(card.localIp, 47984), 4000);
                    try (javax.net.ssl.SSLSocket ss = (javax.net.ssl.SSLSocket) ctx.getSocketFactory().createSocket(raw, card.localIp, 47984, true)) {
                        ss.startHandshake();
                        sb.append("TLS 47984：握手成功 ").append(ss.getSession().getProtocol()).append('\n');
                    }
                }
            } catch (Exception e) {
                sb.append("TLS 47984：失败 ").append(e).append('\n');
            }

            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle("连接诊断")
                    .setMessage(sb.toString())
                    .setPositiveButton("知道了", null)
                    .show());
        }).start();
    }
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        try { unbindService(serviceConnection); } catch (Exception ignored) { }
        super.onDestroy();
    }
}
