import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** 从定稿 SVG 同步生成 Android 自适应前景、单色图层和各密度 PNG。
 * 用法：javac IconGen.java && java -Djava.awt.headless=true IconGen <项目根目录>
 */
public class IconGen {
    record Line(String data, float width, Path2D.Double shape) {}

    // 定稿的函数曲线只使用绝对坐标 M/L/C；矢量资源直接复用原路径。
    static List<Line> load(Path svg) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var paths = factory.newDocumentBuilder().parse(svg.toFile()).getElementsByTagName("path");
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < paths.getLength(); i++) {
            Element el = (Element) paths.item(i);
            String data = el.getAttribute("d");
            Path2D.Double shape = new Path2D.Double();
            for (String cmd : data.split("(?=[A-Za-z])")) {
                String[] p = cmd.substring(1).trim().split("[,\\s]+");
                double x = Double.parseDouble(p[0]), y = Double.parseDouble(p[1]);
                switch (cmd.charAt(0)) {
                    case 'M' -> shape.moveTo(x, y);
                    case 'L' -> shape.lineTo(x, y);
                    case 'C' -> shape.curveTo(x, y, Double.parseDouble(p[2]), Double.parseDouble(p[3]),
                            Double.parseDouble(p[4]), Double.parseDouble(p[5]));
                    default -> throw new IllegalArgumentException(cmd);
                }
            }
            lines.add(new Line(data, Float.parseFloat(el.getAttribute("stroke-width")), shape));
        }
        return lines;
    }

    static String vectorXml(List<Line> lines) {
        // 1024 的白底画布对应 72dp 可见区域，居中放进 108dp 的透明前景。
        StringBuilder xml = new StringBuilder("""
                <?xml version="1.0" encoding="utf-8"?>
                <!-- 由 tools/icon/IconGen.java 从 FreeReader-v2.svg 生成。 -->
                <vector xmlns:android="http://schemas.android.com/apk/res/android"
                    android:width="108dp" android:height="108dp"
                    android:viewportWidth="1536" android:viewportHeight="1536">
                    <group android:translateX="256" android:translateY="256">
                """);
        for (Line line : lines) {
            xml.append("""
                            <path android:strokeColor="#000000" android:strokeWidth="%s"
                                android:strokeLineCap="round" android:strokeLineJoin="round"
                                android:fillColor="#00000000"
                                android:pathData="%s" />
                    """.formatted(line.width, line.data));
        }
        return xml.append("    </group>\n</vector>\n").toString();
    }

    static void renderPng(Path out, int size, boolean round, List<Line> lines) throws Exception {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);
        float rr = size * 0.20f;
        g.fill(round ? new Ellipse2D.Float(0, 0, size, size)
                : new RoundRectangle2D.Float(0, 0, size, size, rr, rr));
        g.scale(size / 1024.0, size / 1024.0);
        g.setColor(Color.BLACK);
        for (Line line : lines) {
            g.setStroke(new BasicStroke(line.width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(line.shape);
        }
        g.dispose();
        ImageIO.write(img, "png", out.toFile());
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        List<Line> lines = load(root.resolve("tools/icon/preview/FreeReader-v2.svg"));
        Path res = root.resolve("app/src/main/res");
        String xml = vectorXml(lines);
        Files.writeString(res.resolve("drawable/ic_launcher_foreground.xml"), xml);
        Files.writeString(res.resolve("drawable/ic_launcher_monochrome.xml"), xml);
        String[] dirs = {"mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi"};
        int[] sizes = {48, 72, 96, 144, 192};
        for (int i = 0; i < dirs.length; i++) {
            Path d = res.resolve(dirs[i]);
            renderPng(d.resolve("ic_launcher.png"), sizes[i], false, lines);
            renderPng(d.resolve("ic_launcher_round.png"), sizes[i], true, lines);
        }
    }
}