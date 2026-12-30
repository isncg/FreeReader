package com.freereader.android.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.freereader.android.finder.FinderActivity;

/**
 * 底部主菜单（书架 / 找书 / 设置），主流 App 底部导航栏样式。
 * 三个页面各自带一条同样高度的导航栏，选中项高亮；切换时用单实例方式跳转，不在栈里堆叠。
 */
public final class BottomNav {

    public static final int TAB_SHELF = 0;
    public static final int TAB_FIND = 1;
    public static final int TAB_SETTINGS = 2;

    private static final int ACTIVE = 0xFF2F6B4F;
    private static final int INACTIVE = 0xFF999999;
    private static final int BAR_HEIGHT_DP = 56;

    private BottomNav() {
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** 生成底部导航栏（含顶部分隔线），selected 为当前选中项。 */
    public static View create(final Activity a, final int selected) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(0xFFFFFFFF);

        View divider = new View(a);
        divider.setBackgroundColor(0xFFE6E6E6);
        wrap.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 1)));

        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xFFFFFFFF);
        bar.setPadding(0, dp(a, 4), 0, dp(a, 4));

        final String[] labels = {"书架", "找书", "设置"};
        final int[] icons = {IconView.SHELF, IconView.SEARCH, IconView.SETTINGS};
        for (int i = 0; i < labels.length; i++) {
            final int tab = i;
            final boolean on = i == selected;
            LinearLayout item = new LinearLayout(a);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setClickable(true);
            item.setContentDescription(labels[i]);

            IconView icon = new IconView(a, icons[i], on ? ACTIVE : INACTIVE);
            item.addView(icon, new LinearLayout.LayoutParams(dp(a, 24), dp(a, 24)));

            TextView tv = new TextView(a);
            tv.setText(labels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, on ? 12 : 11);
            tv.setTextColor(on ? ACTIVE : INACTIVE);
            if (on) tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(a, 2);
            item.addView(tv, tlp);

            item.setOnClickListener(v -> navigate(a, selected, tab));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            ilp.height = dp(a, BAR_HEIGHT_DP - 8);
            bar.addView(item, ilp);
        }
        wrap.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private static void navigate(Activity a, int current, int target) {
        if (target == current) return;
        Class<?> cls;
        if (target == TAB_SHELF) cls = ShelfActivity.class;
        else if (target == TAB_FIND) cls = FinderActivity.class;
        else cls = SettingsActivity.class;
        Intent i = new Intent(a, cls);
        if (target == TAB_SHELF) {
            // 回到已经存在的书架页，不再新建一个
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            a.startActivity(i);
            if (!(a instanceof ShelfActivity)) {
                noAnim(a);
                a.finish();
            } else {
                noAnim(a);
            }
        } else {
            a.startActivity(i);
            noAnim(a);
            // 书架是主页面：从书架切出去保留它，其它页面切走就关掉，避免返回栈越堆越深
            if (!(a instanceof ShelfActivity)) a.finish();
        }
    }

    /** 主菜单切换不加页面切换动画（不要左右滑动）。 */
    private static void noAnim(Activity a) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0);
            a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0);
        }
        a.overridePendingTransition(0, 0);
    }

    /** 手绘线性图标（无 AndroidX / 无矢量资源依赖）。 */
    public static final class IconView extends View {

        public static final int SHELF = 0;      // 书架：三本书 + 隔板
        public static final int SEARCH = 1;     // 找书：放大镜
        public static final int SETTINGS = 2;   // 设置：齿轮
        public static final int HISTORY = 3;    // 历史对话：时钟
        public static final int BROWSER = 4;    // 切换 web 页面：浏览器（地球）
        public static final int PLUS = 5;       // 新对话：加号（不带圆圈）
        public static final int PLUS_CIRCLE = 6; // 图片附件：带圆圈加号
        public static final int SEND = 7;        // 发送：纸飞机
        public static final int DOWNLOAD = 8;    // 下载管理：箭头落入托盘
        public static final int IMPORT = 9;      // 导入：书本 + 加号
        public static final int BACK = 10;       // 返回：左箭头

        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        public IconView(Context c, int kind, int color) {
            super(c);
            this.kind = kind;
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float cx = w / 2f;
            float cy = h / 2f;
            float a = s * 0.38f;
            p.setStrokeWidth(Math.max(2f, s * 0.075f));
            switch (kind) {
                case SHELF: {
                    // 隔板
                    c.drawLine(cx - a * 1.15f, cy + a * 0.95f, cx + a * 1.15f, cy + a * 0.95f, p);
                    // 三本高低不同的书
                    RectF b1 = new RectF(cx - a * 0.85f, cy - a * 0.55f, cx - a * 0.45f, cy + a * 0.95f);
                    RectF b2 = new RectF(cx - a * 0.32f, cy - a * 0.95f, cx + a * 0.08f, cy + a * 0.95f);
                    c.drawRoundRect(b1, a * 0.1f, a * 0.1f, p);
                    c.drawRoundRect(b2, a * 0.1f, a * 0.1f, p);
                    // 第三本斜靠
                    Path p3 = new Path();
                    p3.moveTo(cx + a * 0.42f, cy + a * 0.95f);
                    p3.lineTo(cx + a * 0.62f, cy - a * 0.7f);
                    p3.lineTo(cx + a * 0.92f, cy - a * 0.62f);
                    p3.lineTo(cx + a * 0.72f, cy + a * 0.95f);
                    c.drawPath(p3, p);
                    break;
                }
                case SEARCH: {
                    float ccx = cx - a * 0.18f;
                    float ccy = cy - a * 0.18f;
                    c.drawCircle(ccx, ccy, a * 0.62f, p);
                    c.drawLine(ccx + a * 0.45f, ccy + a * 0.45f, cx + a * 0.95f, cy + a * 0.95f, p);
                    break;
                }
                case SETTINGS: {
                    // 实心齿轮（8 齿 + 中心圆孔，偶奇填充）
                    Path gear = new Path();
                    int teeth = 8;
                    float rOut = a * 0.95f, rIn = a * 0.72f;
                    for (int i = 0; i < teeth * 4; i++) {
                        double ang = Math.toRadians(i * (360.0 / (teeth * 4)) - 90.0);
                        float r = (i % 4 == 0 || i % 4 == 1) ? rOut : rIn;
                        float x = cx + (float) (Math.cos(ang) * r);
                        float y = cy + (float) (Math.sin(ang) * r);
                        if (i == 0) gear.moveTo(x, y);
                        else gear.lineTo(x, y);
                    }
                    gear.close();
                    gear.addCircle(cx, cy, a * 0.3f, Path.Direction.CCW);
                    gear.setFillType(Path.FillType.EVEN_ODD);
                    p.setStyle(Paint.Style.FILL);
                    c.drawPath(gear, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                }
                case HISTORY: {
                    c.drawCircle(cx, cy, a * 0.85f, p);
                    // 时针/分针
                    c.drawLine(cx, cy, cx, cy - a * 0.5f, p);
                    c.drawLine(cx, cy, cx + a * 0.38f, cy + a * 0.18f, p);
                    break;
                }
                case BROWSER: {
                    c.drawCircle(cx, cy, a * 0.85f, p);
                    c.drawLine(cx - a * 0.85f, cy, cx + a * 0.85f, cy, p);
                    Path mer = new Path();
                    mer.moveTo(cx, cy - a * 0.85f);
                    mer.quadTo(cx - a * 0.72f, cy, cx, cy + a * 0.85f);
                    mer.quadTo(cx + a * 0.72f, cy, cx, cy - a * 0.85f);
                    c.drawPath(mer, p);
                    break;
                }
                case PLUS: {
                    p.setStrokeWidth(Math.max(2f, s * 0.09f));
                    c.drawLine(cx - a * 0.85f, cy, cx + a * 0.85f, cy, p);
                    c.drawLine(cx, cy - a * 0.85f, cx, cy + a * 0.85f, p);
                    break;
                }
                case PLUS_CIRCLE: {
                    p.setStrokeWidth(Math.max(2f, s * 0.075f));
                    c.drawCircle(cx, cy, a * 0.9f, p);
                    c.drawLine(cx - a * 0.45f, cy, cx + a * 0.45f, cy, p);
                    c.drawLine(cx, cy - a * 0.45f, cx, cy + a * 0.45f, p);
                    break;
                }
                case SEND: {
                    p.setStrokeWidth(Math.max(2f, s * 0.075f));
                    Path plane = new Path();
                    plane.moveTo(cx - a * 0.95f, cy - a * 0.75f);
                    plane.lineTo(cx + a * 0.95f, cy);
                    plane.lineTo(cx - a * 0.95f, cy + a * 0.75f);
                    plane.lineTo(cx - a * 0.25f, cy);
                    plane.close();
                    c.drawPath(plane, p);
                    break;
                }
                case DOWNLOAD: {
                    // 向下箭头 + 托盘（下载管理）
                    p.setStrokeWidth(Math.max(2f, s * 0.075f));
                    c.drawLine(cx, cy - a * 0.85f, cx, cy + a * 0.25f, p);
                    c.drawLine(cx - a * 0.45f, cy - a * 0.2f, cx, cy + a * 0.25f, p);
                    c.drawLine(cx + a * 0.45f, cy - a * 0.2f, cx, cy + a * 0.25f, p);
                    Path tray = new Path();
                    tray.moveTo(cx - a * 0.95f, cy + a * 0.25f);
                    tray.lineTo(cx - a * 0.95f, cy + a * 0.85f);
                    tray.lineTo(cx + a * 0.95f, cy + a * 0.85f);
                    tray.lineTo(cx + a * 0.95f, cy + a * 0.25f);
                    c.drawPath(tray, p);
                    break;
                }
                case IMPORT: {
                    // 书本 + 加号（导入到书架）
                    p.setStrokeWidth(Math.max(2f, s * 0.075f));
                    RectF book = new RectF(cx - a * 0.8f, cy - a * 0.95f, cx + a * 0.8f, cy + a * 0.95f);
                    c.drawRoundRect(book, a * 0.3f, a * 0.3f, p);
                    c.drawLine(cx - a * 0.15f, cy, cx + a * 0.45f, cy, p);
                    c.drawLine(cx + a * 0.15f, cy - a * 0.3f, cx + a * 0.15f, cy + a * 0.3f, p);
                    break;
                }
                case BACK: {
                    p.setStrokeWidth(Math.max(2f, s * 0.085f));
                    Path chev = new Path();
                    chev.moveTo(cx + a * 0.35f, cy - a * 0.8f);
                    chev.lineTo(cx - a * 0.4f, cy);
                    chev.lineTo(cx + a * 0.35f, cy + a * 0.8f);
                    c.drawPath(chev, p);
                    break;
                }
                default:
                    break;
            }
        }
    }
}
