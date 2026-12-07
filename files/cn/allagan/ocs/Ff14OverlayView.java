package cn.allagan.ocs;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import com.limelight.binding.input.ControllerHandler;

import java.util.ArrayList;
import java.util.List;

/**
 * FF14 专属混合操作层（手柄轴 + 键盘键）。
 *
 * <p>布局（横屏，按 docs/mockups/ff14-layout-v2.html）：
 * <ul>
 *   <li>左右两个摇杆：**走手柄轴**（左=移动/横移，右=视角），不用 WASD</li>
 *   <li>中间两排功能键：上排 Q E R T F G Z X C V B，下排 1-0（紧贴修饰键）</li>
 *   <li>底部修饰键 Ctrl / Alt / Shift / Space：**一次性粘滞**（点一下武装，用完自动释放，再点取消）</li>
 *   <li>左上 Tab：选目标</li>
 *   <li>右上 ⇄：**按住**期间所有功能键带 Ctrl</li>
 *   <li>右下 🔒：**常锁**，点亮后所有功能键永久带 Ctrl，直到再点一次</li>
 * </ul>
 *
 * <p>命名对齐：本类只负责"画 + 触摸状态机"，真正的键/轴发送通过 {@link Sink} 交给 Game。
 */
public class Ff14OverlayView extends View {

    /** 输入出口：由 Game 实现，转发到 Moonlight 的键盘/手柄通道。 */
    public interface Sink {
        void key(boolean down, int keyCode);
        void leftStick(float x, float y);
        void rightStick(float x, float y);
    }

    private static final int GOLD = Color.parseColor("#C8A558");
    private static final int GOLD_HI = Color.parseColor("#ECD9A3");
    private static final int CYAN = Color.parseColor("#58E0D4");
    private static final int BG = Color.parseColor("#B30A1120");

    private static final int[] ROW_UPPER = {
            KeyEvent.KEYCODE_Q, KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_T,
            KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_G, KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_X,
            KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_B};
    private static final String[] ROW_UPPER_TXT = {
            "Q", "E", "R", "T", "F", "G", "Z", "X", "C", "V", "B"};
    private static final int[] ROW_LOWER = {
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_4,
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_8,
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_0};
    private static final String[] ROW_LOWER_TXT = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"};

    private final Sink sink;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();

    /** 一次性粘滞：武装中的修饰键（发送时先按顺序按下，发完释放）。 */
    private boolean armCtrl, armAlt, armShift;
    /** ⇄ 按住：期间所有功能键带 Ctrl。 */
    private boolean holdSwitch;
    /** 🔒 常锁：点亮后所有功能键永久带 Ctrl。 */
    private boolean lockCtrl;

    /** 摇杆状态（-1..1）。 */
    private float lx, ly, rx, ry;
    private int leftPointer = -1, rightPointer = -1;
    private float leftCx, leftCy, rightCx, rightCy, stickR;

    private final List<KeyRect> keys = new ArrayList<>();

    private static final class KeyRect {
        final String label;
        final int keyCode;     // -1 表示特殊键
        final int special;     // 0 普通, 1 Tab, 2 切换, 3 锁定, 4 Ctrl, 5 Alt, 6 Shift, 7 Space
        float cx, cy;
        KeyRect(String label, int keyCode, int special) {
            this.label = label; this.keyCode = keyCode; this.special = special;
        }
        boolean hit(float x, float y, float r) {
            float dx = x - cx, dy = y - cy;
            return dx * dx + dy * dy <= r * r;
        }
    }

    public Ff14OverlayView(Context ctx, Sink sink) {
        super(ctx);
        this.sink = sink;
        setFocusable(false);
        buildKeys();
        stroke.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        setBackgroundColor(Color.TRANSPARENT);
    }

    private void buildKeys() {
        for (int i = 0; i < ROW_UPPER.length; i++) keys.add(new KeyRect(ROW_UPPER_TXT[i], ROW_UPPER[i], 0));
        for (int i = 0; i < ROW_LOWER.length; i++) keys.add(new KeyRect(ROW_LOWER_TXT[i], ROW_LOWER[i], 0));
        keys.add(new KeyRect("Tab", KeyEvent.KEYCODE_TAB, 1));
        keys.add(new KeyRect("⇄", -1, 2));
        keys.add(new KeyRect("🔒", -1, 3));
        keys.add(new KeyRect("Ctrl", -1, 4));
        keys.add(new KeyRect("Alt", -1, 5));
        keys.add(new KeyRect("Shift", -1, 6));
        keys.add(new KeyRect("Space", KeyEvent.KEYCODE_SPACE, 7));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float unit = Math.min(w, h);
        stickR = unit * 0.16f;
        leftCx = w * 0.13f; leftCy = h * 0.75f;
        rightCx = w * 0.87f; rightCy = h * 0.75f;

        float kr = unit * 0.052f;                 // 按键半径
        float gap = kr * 0.34f;
        float rowUpperY = h * 0.775f, rowLowerY = h * 0.855f, modY = h * 0.945f;

        int i = 0;
        float upperW = ROW_UPPER.length * (kr * 2) + (ROW_UPPER.length - 1) * gap;
        float x = (w - upperW) / 2f + kr;
        for (int k = 0; k < ROW_UPPER.length; k++, i++) { keys.get(i).cx = x; keys.get(i).cy = rowUpperY; x += kr * 2 + gap; }

        float lowerW = ROW_LOWER.length * (kr * 2) + (ROW_LOWER.length - 1) * gap;
        x = (w - lowerW) / 2f + kr;
        for (int k = 0; k < ROW_LOWER.length; k++, i++) { keys.get(i).cx = x; keys.get(i).cy = rowLowerY; x += kr * 2 + gap; }

        // 特殊键
        KeyRect tab = keys.get(i++);   tab.cx = w * 0.055f; tab.cy = h * 0.47f;
        KeyRect sw = keys.get(i++);    sw.cx = w * 0.94f;   sw.cy = h * 0.44f;
        KeyRect lock = keys.get(i++);  lock.cx = w * 0.94f; lock.cy = h * 0.60f;
        KeyRect ctrl = keys.get(i++);  ctrl.cx = w * 0.40f; ctrl.cy = modY;
        KeyRect alt = keys.get(i++);   alt.cx = w * 0.475f; alt.cy = modY;
        KeyRect shift = keys.get(i++); shift.cx = w * 0.55f; shift.cy = modY;
        KeyRect space = keys.get(i);   space.cx = w * 0.65f; space.cy = modY;

        paintRadius = kr;
        invalidate();
    }

    private float paintRadius = 40f;

    @Override
    protected void onDraw(Canvas c) {
        float r = paintRadius;
        // 键
        for (KeyRect k : keys) {
            boolean active = isActive(k);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(active ? Color.parseColor("#8FE8BD") : BG);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(active ? CYAN : GOLD);
            stroke.setStrokeWidth(Math.max(2f, r * 0.05f));

            float rr = (k.special == 7) ? r * 1.9f : r;   // Space 拉长
            tmp.set(k.cx - rr, k.cy - r, k.cx + rr, k.cy + r);
            c.drawRoundRect(tmp, r * 0.5f, r * 0.5f, fill);
            c.drawRoundRect(tmp, r * 0.5f, r * 0.5f, stroke);

            text.setColor(active ? Color.parseColor("#08110D") : GOLD_HI);
            text.setTextSize(k.label.length() > 2 ? r * 0.62f : r * 0.78f);
            c.drawText(k.label, k.cx, k.cy + r * 0.28f, text);
        }

        // 摇杆
        drawStick(c, leftCx, leftCy, "移动");
        drawStick(c, rightCx, rightCy, "视角");
    }

    private void drawStick(Canvas c, float cx, float cy, String label) {
        stroke.setColor(Color.parseColor("#5558E0D4"));
        stroke.setStrokeWidth(2f);
        c.drawCircle(cx, cy, stickR, stroke);
        stroke.setColor(Color.parseColor("#44C8A558"));
        c.drawCircle(cx, cy, stickR * 0.66f, stroke);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(Color.parseColor("#CC1A2536"));
        c.drawCircle(cx, cy, stickR * 0.30f, fill);
        text.setColor(Color.parseColor("#7C93B3"));
        text.setTextSize(stickR * 0.24f);
        c.drawText(label, cx, cy + stickR + stickR * 0.42f, text);
    }

    private boolean isActive(KeyRect k) {
        switch (k.special) {
            case 4: return armCtrl;
            case 5: return armAlt;
            case 6: return armShift;
            case 2: return holdSwitch;
            case 3: return lockCtrl;
            default: return false;
        }
    }

    // ---------------- 触摸 ----------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = e.getActionIndex();
                float px = e.getX(idx), py = e.getY(idx);
                if (dist(px, py, leftCx, leftCy) <= stickR * 1.2f) { leftPointer = e.getPointerId(idx); onStick(px, py, true); return true; }
                if (dist(px, py, rightCx, rightCy) <= stickR * 1.2f) { rightPointer = e.getPointerId(idx); onStick(px, py, false); return true; }
                KeyRect k = hitKey(px, py);
                if (k != null) { pressDown(k); return true; }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                for (int i = 0; i < e.getPointerCount(); i++) {
                    int id = e.getPointerId(i);
                    if (id == leftPointer) onStick(e.getX(i), e.getY(i), true);
                    else if (id == rightPointer) onStick(e.getX(i), e.getY(i), false);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = e.getActionIndex();
                int id = e.getPointerId(idx);
                if (id == leftPointer) { leftPointer = -1; lx = ly = 0; sink.leftStick(0, 0); }
                if (id == rightPointer) { rightPointer = -1; rx = ry = 0; sink.rightStick(0, 0); }
                KeyRect k = hitKey(e.getX(idx), e.getY(idx));
                if (k != null) pressUp(k);
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    private static float dist(float x1, float y1, float x2, float y2) {
        float dx = x1 - x2, dy = y1 - y2;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private KeyRect hitKey(float x, float y) {
        for (KeyRect k : keys) if (k.hit(x, y, paintRadius * 1.15f)) return k;
        return null;
    }

    private void onStick(float x, float y, boolean left) {
        float cx = left ? leftCx : rightCx, cy = left ? leftCy : rightCy;
        float dx = (x - cx) / stickR, dy = (y - cy) / stickR;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len > 1f) { dx /= len; dy /= len; }
        if (left) { lx = dx; ly = -dy; sink.leftStick(lx, ly); }
        else { rx = dx; ry = -dy; sink.rightStick(rx, ry); }
    }

    private void pressDown(KeyRect k) {
        switch (k.special) {
            case 4: armCtrl = !armCtrl; invalidate(); return;   // 一次性粘滞：再点取消
            case 5: armAlt = !armAlt; invalidate(); return;
            case 6: armShift = !armShift; invalidate(); return;
            case 2: holdSwitch = true; invalidate(); return;    // ⇄ 按住
            case 3: lockCtrl = !lockCtrl; invalidate(); return;  // 🔒 常锁
            default: break;
        }
        // 功能键：先按修饰键（Ctrl → Alt → Shift），再按主键；松开立即释放
        boolean ctrl = armCtrl || holdSwitch || lockCtrl;
        if (ctrl) sink.key(true, KeyEvent.KEYCODE_CTRL_LEFT);
        if (armAlt) sink.key(true, KeyEvent.KEYCODE_ALT_LEFT);
        if (armShift) sink.key(true, KeyEvent.KEYCODE_SHIFT_LEFT);
        sink.key(true, k.keyCode);

        // 一次性：记录本次用到的修饰键，发完就释放武装（常锁/按住不受影响）
        wasArmedAtDown = ctrl;
        wasAltAtDown = armAlt;
        wasShiftAtDown = armShift;
        boolean wasArm = armCtrl || armAlt || armShift;
        armCtrl = armAlt = armShift = false;
        if (wasArm) invalidate();
    }

    private void pressUp(KeyRect k) {
        switch (k.special) {
            case 4: case 5: case 6: case 3: return;
            case 2: holdSwitch = false; invalidate(); return;
            default: break;
        }
        // 释放主键与修饰键（顺序反着来）
        sink.key(false, k.keyCode);
        boolean ctrl = lockCtrl || holdSwitch || wasArmedAtDown;
        if (ctrl) sink.key(false, KeyEvent.KEYCODE_CTRL_LEFT);
        if (wasAltAtDown) sink.key(false, KeyEvent.KEYCODE_ALT_LEFT);
        if (wasShiftAtDown) sink.key(false, KeyEvent.KEYCODE_SHIFT_LEFT);
        wasArmedAtDown = wasAltAtDown = wasShiftAtDown = false;
    }

    // 记录按下瞬间的修饰状态（因为 pressDown 会立即清空武装）
    private boolean wasArmedAtDown, wasAltAtDown, wasShiftAtDown;

    /** 由 Game 调用：设置手柄 Sink 时同步（保留给未来直接绑 ControllerHandler 用）。 */
    public void bindController(ControllerHandler handler) {
        // 目前轴通过 Sink 转发；保留此入口方便后续直连
    }
}
