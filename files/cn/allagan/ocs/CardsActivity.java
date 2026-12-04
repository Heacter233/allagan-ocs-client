package cn.allagan.ocs;

import android.app.Activity;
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

    private LinearLayout list;
    private TextView empty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        renderCards();
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderCards();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#040A14"));
        root.setPadding(dp(16), dp(18), dp(16), dp(16));

        TextView title = new TextView(this);
        title.setText("亚拉戈远程控制终端");
        title.setTextColor(Color.parseColor("#EAF4FF"));
        title.setTextSize(20);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView notice = new TextView(this);
        notice.setText("基于 Moonlight 开源项目（GPL-3.0）");
        notice.setTextColor(Color.parseColor("#63B4FF"));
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
        empty.setTextColor(Color.parseColor("#9DB6CF"));
        empty.setTextSize(13);
        empty.setPadding(0, dp(20), 0, 0);
        list.addView(empty);

        Button add = new Button(this);
        add.setText("添加电脑（输入用户码）");
        add.setAllCaps(false);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        ap.topMargin = dp(12);
        add.setLayoutParams(ap);
        add.setOnClickListener(v -> startActivity(new Intent(this, ResolverActivity.class)));
        root.addView(add);

        TextView tip = new TextView(this);
        tip.setText("长按卡片可删除。每张卡对应一个用户码。");
        tip.setTextColor(Color.parseColor("#9DB6CF"));
        tip.setTextSize(11);
        tip.setPadding(0, dp(8), 0, 0);
        root.addView(tip);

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
                new int[]{Color.parseColor("#12263D"), Color.parseColor("#0C1B2E")});
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), Color.parseColor("#402F8BFF"));
        box.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        box.setLayoutParams(lp);

        TextView name = new TextView(this);
        name.setText(card.name == null || card.name.isEmpty() ? card.code : card.name);
        name.setTextColor(Color.parseColor("#EAF4FF"));
        name.setTextSize(16);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        box.addView(name);

        TextView sub = new TextView(this);
        sub.setText("用户码 " + card.code + " · " + card.host);
        sub.setTextColor(Color.parseColor("#9DB6CF"));
        sub.setTextSize(12);
        sub.setPadding(0, dp(4), 0, 0);
        box.addView(sub);

        TextView go = new TextView(this);
        go.setText("点击进入");
        go.setTextColor(Color.parseColor("#63B4FF"));
        go.setTextSize(12);
        go.setPadding(0, dp(8), 0, 0);
        box.addView(go);

        box.setOnClickListener(v -> openCard(card));
        box.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle("删除卡片")
                    .setMessage("确定删除 " + card.code + " 吗？")
                    .setPositiveButton("删除", (d, w) -> {
                        LoopbackProxy.get().stopRoute(card.localIp);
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

                runOnUiThread(() -> openPairing(card));
            } catch (Exception e) {
                runOnUiThread(() -> toast("解析失败：" + e.getMessage()));
            }
        }).start();
    }

    private void openPairing(OcsCard card) {
        Intent i = new Intent(this, com.limelight.preferences.AddComputerManually.class);
        i.putExtra("cn.allagan.ocs.EXTRA_HOST", card.localIp);
        startActivity(i);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
