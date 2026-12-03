package cn.allagan.ocs;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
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
        root.setBackgroundColor(Color.parseColor("#F3F5F9"));

        TextView title = new TextView(this);
        title.setText("亚拉戈远程控制终端");
        title.setTextSize(22);
        title.setTextColor(Color.parseColor("#0F172A"));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("输入电脑上显示的用户码（8 位）");
        sub.setTextSize(13);
        sub.setTextColor(Color.parseColor("#64748B"));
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
        status.setTextColor(Color.parseColor("#DC2626"));
        status.setPadding(0, dp(12), 0, 0);
        root.addView(status);

        TextView notice = new TextView(this);
        notice.setTextSize(11);
        notice.setTextColor(Color.parseColor("#94A3B8"));
        notice.setPadding(0, dp(16), 0, 0);
        notice.setText("基于 Moonlight / 阿西西 修改 · GPL-3.0 · 非官方版本\n"
                + "上游源码：github.com/Axixi2233/moonlight-android");
        root.addView(notice);

        setContentView(root);
    }

    private void onConnect() {
        String code = codeInput.getText().toString().trim().toUpperCase();
        if (code.length() < 6) {
            status.setText("用户码至少 6 位");
            return;
        }
        prefs.edit().putString("last_code", code).apply();
        status.setText("正在解析…");

        final String endpoint = Config.resolveEndpoint(this);
        if (endpoint == null) {
            status.setText("没有可用的地址服务：请在设置里填写，或让构筑者预制");
            return;
        }

        new Thread(() -> {
            try {
                ResolverClient.Address addr = ResolverClient.resolve(endpoint, code, Config.publicKey());
                runOnUiThread(() -> openPc(addr.host, addr.port, code, addr.ports));
            } catch (Exception e) {
                runOnUiThread(() -> status.setText("解析失败：" + e.getMessage()));
            }
        }).start();
    }

    private void openPc(String host, int port, String code, String ports) {
        status.setText("已解析 " + host + ":" + port + "，正在打开…");

        // 如果配置了「公网端口 ≠ 内核端口」，就在本机起回环代理，内核改连 127.0.0.2
        String targetHost = host;
        int targetPort = port;
        int[][] serverMap = Config.parseMap(ports);
        int[][] tcpMap = serverMap != null ? Config.tcpPart(serverMap) : Config.tcpMap(this);
        if (tcpMap != null) {
            try {
                int[][] udpMap = serverMap != null ? Config.udpPart(serverMap) : Config.udpMap(this);
                LoopbackProxy.get().start(host, tcpMap, udpMap);
                targetHost = LoopbackProxy.get().localHost();
                targetPort = 47989;
                status.setText("已启动本机端口代理(" + targetHost + ") → " + host);
                Toast.makeText(this, "端口代理 " + targetHost + " → " + host, Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                status.setText("端口代理启动失败：" + e.getMessage());
                Toast.makeText(this, "端口代理启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                return;
            }
        }

        Intent intent = new Intent(this, PcView.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        // 让原生的「添加电脑」直接拿到地址（PcView / AddComputerManually 的 2 行补丁）
        intent.putExtra(EXTRA_HOST, targetPort == 47989 ? targetHost : targetHost + ":" + targetPort);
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