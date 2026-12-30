package com.freereader.android.core.tests;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Inline;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Style;
import com.freereader.android.core.ir.TextRun;
import com.freereader.android.core.paginate.BlockLayout;
import com.freereader.android.core.paginate.BlockLayoutFactory;

/** JVM 测试公共件：断言 + 假度量工厂（每字符 10px，每行 20px）。 */
public final class TestUtil {

    public static int checks = 0;
    public static int failures = 0;

    private TestUtil() {
    }

    public static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            failures++;
            System.out.println("  FAIL: " + msg);
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 1; i < Math.min(st.length, 4); i++) {
                System.out.println("        at " + st[i]);
            }
        }
    }

    public static void eq(long actual, long expected, String msg) {
        check(actual == expected, msg + " (expected " + expected + ", got " + actual + ")");
    }

    public static void eq(String actual, String expected, String msg) {
        check(actual == null ? expected == null : actual.equals(expected),
                msg + " (expected [" + expected + "], got [" + actual + "])");
    }

    public static void near(double actual, double expected, double tol, String msg) {
        check(Math.abs(actual - expected) <= tol, msg + " (expected " + expected + " ±" + tol + ", got " + actual + ")");
    }

    public static Paragraph para(String text) {
        Paragraph p = new Paragraph();
        p.inlines.add(new TextRun(text, null));
        return p;
    }

    // ---------- 假度量 ----------

    public static final class FakeLayout implements BlockLayout {
        public final int lineCount;
        public final int charsPerLine;
        public final int chars;
        public final float lineHeight;

        public FakeLayout(int chars, int charsPerLine, float lineHeight) {
            this.chars = chars;
            this.charsPerLine = Math.max(1, charsPerLine);
            this.lineHeight = lineHeight;
            this.lineCount = chars == 0 ? 0 : (chars + this.charsPerLine - 1) / this.charsPerLine;
        }

        @Override
        public int lineCount() {
            return lineCount;
        }

        @Override
        public float lineTop(int i) {
            return i * lineHeight;
        }

        @Override
        public float lineBottom(int i) {
            return (i + 1) * lineHeight;
        }

        @Override
        public int lineStart(int i) {
            return Math.min(chars, i * charsPerLine);
        }

        @Override
        public int lineEnd(int i) {
            return Math.min(chars, (i + 1) * charsPerLine);
        }
    }

    public static final class FakeFactory implements BlockLayoutFactory {
        public final float charWidth;
        public final float lineHeight;
        public int layoutCalls = 0;

        public FakeFactory(float charWidth, float lineHeight) {
            this.charWidth = charWidth;
            this.lineHeight = lineHeight;
        }

        @Override
        public BlockLayout layout(Block b, float width) {
            layoutCalls++;
            String t = b.plainText();
            int cpl = Math.max(1, (int) Math.floor(width / charWidth));
            return new FakeLayout(t.length(), cpl, lineHeight);
        }

        @Override
        public float marginTop(Block b) {
            return Float.isNaN(b.style.marginTopEm) ? 0f : b.style.marginTopEm;
        }

        @Override
        public float marginBottom(Block b) {
            return Float.isNaN(b.style.marginBottomEm) ? 0f : b.style.marginBottomEm;
        }
    }

    public static Block styled(Block b, float marginTop, float marginBottom) {
        Style s = b.style;
        if (!Float.isNaN(marginTop)) s.marginTopEm = marginTop;
        if (!Float.isNaN(marginBottom)) s.marginBottomEm = marginBottom;
        return b;
    }

    public static String blockText(Block b) {
        return b.plainText();
    }

    public static Block firstBlock(Block b) {
        return b;
    }

    public static Inline unusedInline() {
        return null;
    }
}
