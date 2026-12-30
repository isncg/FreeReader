import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.File;
import java.io.FileWriter;
import java.util.Locale;

/**
 * FreeReader app 图标生成器（按手绘草图 + 几何关系示意图重画）。
 *
 * 几何（108x108 画布，中心 54,54）：
 *  - 摊开的书两页，左右对称；书脊中线 x=54（顶 41.1 → 底尖 62.2）。
 *  - 每页顶边是向上凸的穹顶弧（中点 36.6）；外缘线向上收拢（顶 x=33.3 → 底 x=28.85，透视消失点在上方）。
 *  - 页底：外角 57.3 向下弯到书脊底尖 62.2（V 形弧）。
 *  - 页内文字行是穹顶弧（向上凸，顶点在中线），行距按 t1/t2 = C（几何等比，上小下大）排布；
 *    文字短划顺着弧的切线方向（满足透视）。
 *  - 底部波浪页边：对称余弦，向左右超出卷边（卷边底端 x=39.6/68.4，波浪 x=31..77）。
 *
 * 用法：javac IconGen.java && java -Djava.awt.headless=true IconGen <项目根目录>
 */
public class IconGen {

    static final double ZOOM = 1.20;   // 放大填满图标（最远点半径≈35.2，仍在 72dp 可见圆形内）
    static final int INK = 0x1A1A1A;

    static double X(double x) { return 54 + (x - 54) * ZOOM; }
    static double Y(double y) { return 54 + (y - 54) * ZOOM; }
    static String f(double v) { return String.format(Locale.US, "%.2f", v).replaceAll("\\.?0+$", ""); }

    // ---- 页面几何 ----
    static final float SPINE_X = 54f;
    static final float TOP_SPINE = 41.1f;      // 页顶在书脊处 y
    static final float TOP_OUTER = 41.1f;      // 页顶在外角处 y
    static final float TOP_DOME_DROP = 18.06f; // y_top(s) = 41.1 - 18.06*s*(1-s)  → 中点(0.5) 36.6
    static final float BOT_SPINE = 62.2f;      // 页底尖端（V 尖）y
    static final float BOT_OUTER = 57.3f;      // 页底在外角处 y
    static final float OUTER_TOP_X = 33.3f;    // 外缘：顶宽 20.7
    static final float OUTER_BOT_X = 28.85f;   // 外缘：底宽 25.15（向下张开 = 向上收拢）

    static float yTop(float s) { return TOP_SPINE - TOP_DOME_DROP * s * (1f - s); }
    static float yBot(float s) { return BOT_SPINE - 6.132f * s + 1.232f * s * s; } // s=0:62.2, s=0.55:59.2, s=1:57.3
    static float xOuter(float v) { return OUTER_TOP_X + (OUTER_BOT_X - OUTER_TOP_X) * v; }

    /** 页内点：s=0 书脊 → 1 外缘；v=0 页顶 → 1 页底。left=true 左页，false 右页。 */
    static float px(float s, float v, boolean left) {
        float x = SPINE_X - (SPINE_X - xOuter(v)) * s;
        return left ? x : 108f - x;
    }
    static float py(float s, float v) {
        return yTop(s) * (1f - v) + yBot(s) * v;
    }

    // 文字行位置（t1/t2 = C 等比：间距上小下大，C≈0.847，5 段填满 41.1→62.2）
    // 文字行位置 v（3 行文字 → 4 段间距沿书脊中线等比 t1/t2 = 0.847，上小下大；
    // 上、下各留 1.9 单位边距，行与上下边缘不相交）
    static final float[] ROW_V = {0.247f, 0.433f, 0.652f};
    // 每行文字短划 [s1, s2]（左页；右页镜像）
    static final float[][][] ROW_DASH = {
            {{0.18f, 0.44f}, {0.54f, 0.84f}},
            {{0.12f, 0.30f}, {0.40f, 0.62f}, {0.72f, 0.86f}},
            {{0.16f, 0.46f}, {0.56f, 0.86f}},
    };

    // ---- 轮廓曲线（108 坐标） ----
    // 顶边穹顶弧（左页，书脊→外角）：M54,41.1 C42.9,35.1 36.0,35.1 33.3,41.1
    static final float[] TOP_LEFT = {54, 41.1f, 42.9f, 35.1f, 36.0f, 35.1f, 33.3f, 41.1f};
    static final float[] TOP_RIGHT = {54, 41.1f, 65.1f, 35.1f, 72.0f, 35.1f, 74.7f, 41.1f};
    // 外缘线（近似直线，微弯）
    static final float[] EDGE_LEFT = {33.3f, 41.1f, 32.4f, 46.6f, 30.2f, 52.4f, 28.85f, 57.3f};
    static final float[] EDGE_RIGHT = {74.7f, 41.1f, 75.6f, 46.6f, 77.8f, 52.4f, 79.15f, 57.3f};
    // 页底弧（外角→书脊底尖，向书脊下弯）
    static final float[] BOT_LEFT = {28.85f, 57.3f, 37.87f, 58.2f, 46.25f, 59.83f, 54, 62.2f};
    static final float[] BOT_RIGHT = {79.15f, 57.3f, 70.13f, 58.2f, 61.75f, 59.83f, 54, 62.2f};
    // 页块左右卷边（外角向下内收）
    static final float[] CURL_LEFT = {28.85f, 57.3f, 27.2f, 63.5f, 31.0f, 69.2f, 39.6f, 71.5f};
    static final float[] CURL_RIGHT = {79.15f, 57.3f, 80.8f, 63.5f, 77.0f, 69.2f, 68.4f, 71.5f};

    // 底部波浪：对称余弦 4 周期，超出左右卷边（x 39.6..68.4 → 29.5..78.5）
    static final float WAVE_X0 = 31f, WAVE_X1 = 77f;
    static final float WAVE_HALF = (WAVE_X1 - WAVE_X0) / 8f;
    static final float WAVE_BASE = 70.7f, WAVE_AMP = 1.7f;

    static float[][] waveSegments() {
        float[][] segs = new float[8][8];
        for (int i = 0; i < 8; i++) {
            float x0 = WAVE_X0 + i * WAVE_HALF;
            float x1 = x0 + WAVE_HALF;
            float y0 = WAVE_BASE + (i % 2 == 0 ? WAVE_AMP : -WAVE_AMP);
            float y1 = WAVE_BASE + (i % 2 == 0 ? -WAVE_AMP : WAVE_AMP);
            float k = WAVE_HALF * 0.3642f;
            segs[i] = new float[]{x0, y0, x0 + k, y0, x1 - k, y1, x1, y1};
        }
        return segs;
    }

    /** 文字短划：两端点 + 过中点的二次贝塞尔控制点（沿弧线）。 */
    static float[] dashPoints(float s1, float s2, float v, boolean left) {
        float x1 = px(s1, v, left), y1 = py(s1, v);
        float x2 = px(s2, v, left), y2 = py(s2, v);
        float sm = (s1 + s2) / 2f;
        float xm = px(sm, v, left), ym = py(sm, v);
        float cx = 2 * xm - (x1 + x2) / 2f;
        float cy = 2 * ym - (y1 + y2) / 2f;
        return new float[]{x1, y1, cx, cy, x2, y2};
    }

    static Path2D.Float cubic(float[] d) {
        Path2D.Float p = new Path2D.Float();
        p.moveTo(d[0], d[1]);
        for (int i = 2; i + 5 < d.length; i += 6) {
            p.curveTo(d[i], d[i + 1], d[i + 2], d[i + 3], d[i + 4], d[i + 5]);
        }
        return p;
    }

    static void drawBook(Graphics2D g) {
        g.setColor(new Color(INK));
        // 主体线条
        g.setStroke(new BasicStroke(2.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(cubic(TOP_LEFT));
        g.draw(cubic(TOP_RIGHT));
        g.draw(cubic(EDGE_LEFT));
        g.draw(cubic(EDGE_RIGHT));
        g.draw(cubic(BOT_LEFT));
        g.draw(cubic(BOT_RIGHT));
        g.draw(new Line2D.Float(54, 41.1f, 54, 62.2f)); // 书脊
        // 页块左右卷边（略粗）
        g.setStroke(new BasicStroke(3.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(cubic(CURL_LEFT));
        g.draw(cubic(CURL_RIGHT));
        // 底部对称波浪
        Path2D.Float w = new Path2D.Float();
        boolean first = true;
        for (float[] s : waveSegments()) {
            if (first) {
                w.moveTo(s[0], s[1]);
                first = false;
            } else {
                w.lineTo(s[0], s[1]);
            }
            w.curveTo(s[2], s[3], s[4], s[5], s[6], s[7]);
        }
        g.draw(w);
        // 文字行：穹顶弧 + 等比行距 + 顺弧切线短划
        g.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int r = 0; r < ROW_V.length; r++) {
            for (float[] seg : ROW_DASH[r]) {
                for (boolean left : new boolean[]{true, false}) {
                    float[] d = dashPoints(seg[0], seg[1], ROW_V[r], left);
                    Path2D.Float p = new Path2D.Float();
                    p.moveTo(d[0], d[1]);
                    p.quadTo(d[2], d[3], d[4], d[5]);
                    g.draw(p);
                }
            }
        }
    }

    // ---- 矢矢量 pathData（应用 ZOOM） ----
    static String pathCubic(float[] d) {
        StringBuilder sb = new StringBuilder();
        sb.append("M").append(f(X(d[0]))).append(",").append(f(Y(d[1])));
        for (int i = 2; i + 5 < d.length; i += 6) {
            sb.append("C").append(f(X(d[i]))).append(",").append(f(Y(d[i + 1]))).append(" ")
              .append(f(X(d[i + 2]))).append(",").append(f(Y(d[i + 3]))).append(" ")
              .append(f(X(d[i + 4]))).append(",").append(f(Y(d[i + 5])));
        }
        return sb.toString();
    }

    static String pathLine(float x1, float y1, float x2, float y2) {
        return "M" + f(X(x1)) + "," + f(Y(y1)) + "L" + f(X(x2)) + "," + f(Y(y2));
    }

    static String pathWave() {
        StringBuilder sb = new StringBuilder();
        for (float[] s : waveSegments()) {
            if (sb.length() == 0) {
                sb.append("M").append(f(X(s[0]))).append(",").append(f(Y(s[1])));
            } else {
                sb.append("L").append(f(X(s[0]))).append(",").append(f(Y(s[1])));
            }
            sb.append("C").append(f(X(s[2]))).append(",").append(f(Y(s[3]))).append(" ")
              .append(f(X(s[4]))).append(",").append(f(Y(s[5]))).append(" ")
              .append(f(X(s[6]))).append(",").append(f(Y(s[7])));
        }
        return sb.toString();
    }

    static String pathText() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < ROW_V.length; r++) {
            for (float[] seg : ROW_DASH[r]) {
                for (boolean left : new boolean[]{true, false}) {
                    float[] d = dashPoints(seg[0], seg[1], ROW_V[r], left);
                    if (sb.length() > 0) sb.append(" ");
                    sb.append("M").append(f(X(d[0]))).append(",").append(f(Y(d[1])))
                      .append("Q").append(f(X(d[2]))).append(",").append(f(Y(d[3]))).append(" ")
                      .append(f(X(d[4]))).append(",").append(f(Y(d[5])));
                }
            }
        }
        return sb.toString();
    }

    static String strokePath(String data, double width, boolean capRound, boolean fillNone) {
        StringBuilder sb = new StringBuilder();
        sb.append("        <path android:strokeColor=\"#1A1A1A\" android:strokeWidth=\"").append(f(width)).append("\"\n");
        if (capRound) {
            sb.append("            android:strokeLineCap=\"round\" android:strokeLineJoin=\"round\"\n");
        }
        if (fillNone) {
            sb.append("            android:fillColor=\"#00000000\"\n");
        }
        sb.append("            android:pathData=\"").append(data).append("\" />\n");
        return sb.toString();
    }

    static String vectorXml() {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        sb.append("<!-- FreeReader app 图标：摊开的书（黑色线稿，按手绘草图+几何关系示意图重画）。坐标由 tools/icon/IconGen.java 统一计算，勿手改。 -->\n");
        sb.append("<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"\n");
        sb.append("    android:width=\"108dp\"\n");
        sb.append("    android:height=\"108dp\"\n");
        sb.append("    android:viewportWidth=\"108\"\n");
        sb.append("    android:viewportHeight=\"108\">\n");
        sb.append("    <group>\n");
        sb.append(strokePath(pathCubic(TOP_LEFT), 2.7, true, true));
        sb.append(strokePath(pathCubic(TOP_RIGHT), 2.7, true, true));
        sb.append(strokePath(pathCubic(EDGE_LEFT), 2.7, true, true));
        sb.append(strokePath(pathCubic(EDGE_RIGHT), 2.7, true, true));
        sb.append(strokePath(pathCubic(BOT_LEFT), 2.7, true, true));
        sb.append(strokePath(pathCubic(BOT_RIGHT), 2.7, true, true));
        sb.append(strokePath(pathLine(54, 41.1f, 54, 62.2f), 2.7, true, false));
        sb.append(strokePath(pathCubic(CURL_LEFT), 3.1, true, true));
        sb.append(strokePath(pathCubic(CURL_RIGHT), 3.1, true, true));
        sb.append(strokePath(pathWave(), 2.7, true, true));
        sb.append(strokePath(pathText(), 1.9, true, false));
        sb.append("    </group>\n");
        sb.append("</vector>\n");
        return sb.toString();
    }

    // ---- PNG 渲染 ----
    static void renderPng(File out, int size, boolean round) throws Exception {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setColor(Color.WHITE);
        if (round) {
            g.fill(new Ellipse2D.Float(0, 0, size, size));
        } else {
            float rr = size * 0.20f;
            g.fill(new RoundRectangle2D.Float(0, 0, size, size, rr, rr));
        }
        float scale = size / 108f;
        g.translate(size / 2f, size / 2f);
        g.scale(scale * (float) ZOOM, scale * (float) ZOOM);
        g.translate(-54, -54);
        drawBook(g);
        g.dispose();
        ImageIO.write(img, "png", out);
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        File res = new File(root, "app/src/main/res");

        File drawable = new File(res, "drawable");
        drawable.mkdirs();
        String xml = vectorXml();
        try (FileWriter w = new FileWriter(new File(drawable, "ic_launcher_foreground.xml"))) {
            w.write(xml);
        }
        try (FileWriter w = new FileWriter(new File(drawable, "ic_launcher_monochrome.xml"))) {
            w.write(xml);
        }

        File values = new File(res, "values");
        values.mkdirs();
        try (FileWriter w = new FileWriter(new File(values, "colors.xml"))) {
            w.write("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n"
                    + "    <color name=\"ic_launcher_background\">#FFFFFF</color>\n"
                    + "</resources>\n");
        }

        File any = new File(res, "mipmap-anydpi-v26");
        any.mkdirs();
        String adaptive = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<adaptive-icon xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                + "    <background android:drawable=\"@color/ic_launcher_background\" />\n"
                + "    <foreground android:drawable=\"@drawable/ic_launcher_foreground\" />\n"
                + "    <monochrome android:drawable=\"@drawable/ic_launcher_monochrome\" />\n"
                + "</adaptive-icon>\n";
        try (FileWriter w = new FileWriter(new File(any, "ic_launcher.xml"))) {
            w.write(adaptive);
        }
        try (FileWriter w = new FileWriter(new File(any, "ic_launcher_round.xml"))) {
            w.write(adaptive);
        }

        String[] dirs = {"mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi"};
        int[] sizes = {48, 72, 96, 144, 192};
        for (int i = 0; i < dirs.length; i++) {
            File d = new File(res, dirs[i]);
            d.mkdirs();
            renderPng(new File(d, "ic_launcher.png"), sizes[i], false);
            renderPng(new File(d, "ic_launcher_round.png"), sizes[i], true);
        }
        File outDir = new File(System.getProperty("java.io.tmpdir"), "freereader-icon-preview");
        outDir.mkdirs();
        renderPng(new File(outDir, "final-512.png"), 512, false);
        renderPng(new File(outDir, "final-192-round.png"), 192, true);
        System.out.println("generated");
    }
}
