package cn.allagan.ocs;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * DEBUG 面板（从解析页连点 7 次版本信息进入，或由设置里的隐藏入口打开）。
 *
 * <p>只做四件事：开关记录、看最近日志、导出日志、切 P2P 打洞模式。</p>
 */
public class OcsDebugActivity extends Activity {

    private static final int REQ_EXPORT = 3001;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView preview;
    private Switch toggle;
    private RadioGroup modeGroup;
    /** 三个单选按钮的 id（自生成，避免为 DEBUG 面板新增资源）。 */
    private final int[] modeIds = { 0, 0, 0 };

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            render();
            if (OcsDebug.recording()) handler.postDelayed(this, 1500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        OcsDebug.event("UI", "打开 DEBUG 面板");
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
        handler.removeCallbacks(refresh);
        if (OcsDebug.recording()) handler.postDelayed(refresh, 1500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresh);
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0B1220"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(28), dp(20), dp(24));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("DEBUG 记录");
        title.setTextSize(22);
        title.setTextColor(Color.parseColor("#E8F1FF"));
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("记录串流/打洞/会话上报的时间线，结束后导出 log 交给开发者。"
                + "版本 " + OcsDebug.appVersion(this));
        hint.setTextSize(12);
        hint.setTextColor(Color.parseColor("#8FA6C4"));
        hint.setPadding(0, dp(6), 0, dp(16));
        root.addView(hint);

        // 开关
        toggle = new Switch(this);
        toggle.setText("开启记录");
        toggle.setTextColor(Color.parseColor("#E8F1FF"));
        toggle.setChecked(OcsDebug.enabled(this));
        toggle.setOnCheckedChangeListener((b, checked) -> {
            OcsDebug.setEnabled(this, checked);
            render();
        });
        root.addView(toggle);

        status = new TextView(this);
        status.setTextSize(12);
        status.setTextColor(Color.parseColor("#4FE3B0"));
        status.setPadding(0, dp(8), 0, dp(12));
        root.addView(status);

        // P2P 打洞模式
        TextView modeLabel = new TextView(this);
        modeLabel.setText("P2P 打洞模式（下次连接串流生效）");
        modeLabel.setTextSize(13);
        modeLabel.setTextColor(Color.parseColor("#C7D6EE"));
        modeLabel.setPadding(0, dp(8), 0, dp(6));
        root.addView(modeLabel);

        modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        modeIds[0] = View.generateViewId();
        modeIds[1] = View.generateViewId();
        modeIds[2] = View.generateViewId();
        addMode(modeGroup, modeIds[0], "TCP 打洞（默认，禁用 UDP 打洞）");
        addMode(modeGroup, modeIds[1], "UDP 打洞（兼容旧行为）");
        addMode(modeGroup, modeIds[2], "自动（两种都允许）");
        String current = Config.p2pMode(this);
        int checked = Config.P2P_UDP.equals(current) ? modeIds[1]
                : Config.P2P_AUTO.equals(current) ? modeIds[2] : modeIds[0];
        modeGroup.check(checked);
        modeGroup.setOnCheckedChangeListener((g, id) -> {
            String mode = id == modeIds[1] ? Config.P2P_UDP
                    : id == modeIds[2] ? Config.P2P_AUTO : Config.P2P_TCP;
            Config.setP2pMode(this, mode);
            // 让下一次连接真正按新模式重建内核（否则会复用上一次已启动的实例）
            try {
                if (EasyTierNative.loaded) EasyTierNative.nativeStop();
                EasyTierNative.lastStartCode = -99;
            } catch (Throwable ignored) {
            }
            OcsDebug.event("CONFIG", "P2P 模式切换为 " + mode);
            toast("已切换：" + Config.describeP2p(mode) + "（重连串流生效）");
        });
        root.addView(modeGroup);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(14), 0, dp(10));

        Button export = new Button(this);
        export.setText("导出日志");
        export.setOnClickListener(v -> exportLog());
        actions.addView(export, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button stop = new Button(this);
        stop.setText("停止");
        stop.setOnClickListener(v -> {
            OcsDebug.setEnabled(this, false);
            toggle.setChecked(false);
            render();
        });
        actions.addView(stop, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(actions);

        Button refreshBtn = new Button(this);
        refreshBtn.setText("刷新预览");
        refreshBtn.setOnClickListener(v -> render());
        root.addView(refreshBtn);

        TextView previewLabel = new TextView(this);
        previewLabel.setText("最近日志");
        previewLabel.setTextSize(12);
        previewLabel.setTextColor(Color.parseColor("#8FA6C4"));
        previewLabel.setPadding(0, dp(12), 0, dp(6));
        root.addView(previewLabel);

        preview = new TextView(this);
        preview.setTextSize(10);
        preview.setTypeface(Typeface.MONOSPACE);
        preview.setTextColor(Color.parseColor("#A9C0DE"));
        preview.setBackgroundColor(Color.parseColor("#060B14"));
        preview.setPadding(dp(10), dp(10), dp(10), dp(10));
        preview.setMovementMethod(new ScrollingMovementMethod());
        preview.setGravity(Gravity.START);
        root.addView(preview);

        return scroll;
    }

    private void addMode(RadioGroup group, int id, String label) {
        RadioButton rb = new RadioButton(this);
        rb.setText(label);
        rb.setTextSize(13);
        rb.setTextColor(Color.parseColor("#C7D6EE"));
        rb.setId(id);
        group.addView(rb);
    }

    private void render() {
        if (status != null) status.setText(OcsDebug.status(this));
        if (preview != null) {
            String tail = OcsDebug.tail(120);
            preview.setText(tail.isEmpty() ? "（暂无记录）" : tail);
        }
    }

    private void exportLog() {
        if (OcsDebug.recording()) {
            OcsDebug.event("UI", "导出前先停止记录");
            OcsDebug.setEnabled(this, false);
            if (toggle != null) toggle.setChecked(false);
        }
        String path = OcsDebug.lastFilePath(this);
        if (path.isEmpty()) {
            toast("还没有可导出的日志");
            return;
        }
        String name = new java.io.File(path).getName();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(intent, REQ_EXPORT);
        } catch (Throwable t) {
            toast("系统没有文件选择器，无法导出");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_EXPORT) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        boolean ok = OcsDebug.exportTo(this, uri);
        toast(ok ? "已导出" : "导出失败");
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
