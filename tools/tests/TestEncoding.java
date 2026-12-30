package com.freereader.android.core.tests;

import com.freereader.android.core.text.EncodingDetect;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

public final class TestEncoding {

    private static final String SC = "第一章 开始\n这是一个中文电子书阅读器的测试文本。我们的目标是舒适的阅读体验，"
            + "所以要判断编码是否正确，段落之间要有足够多的常用汉字和标点。天气很好，我们去公园散步，看到很多人在读书。";
    private static final String TRAD = "第一章 開始\n這是一個中文電子書閱讀器的測試文本。我們的目標是舒適的閱讀體驗，"
            + "所以要判斷編碼是否正確，段落之間要有足夠多的常用漢字和標點。天氣很好，我們去公園散步，看到很多人在讀書。";
    private static final String JP = "第一章 始まり\nこれは日本語のテストです。読書体験を大切にします。"
            + "本を読むことは楽しいです。図書館で借りた小説を読んでいます。";
    private static final String KR = "첫 번째 장\n이것은 한국어 테스트입니다. 편안한 독서 경험을 중요하게 생각합니다. "
            + "책을 읽는 것은 즐거운 일입니다. 도서관에서 빌린 소설을 읽고 있습니다.";

    private TestEncoding() {
    }

    private static byte[] enc(String s, String cs) {
        return s.getBytes(Charset.forName(cs));
    }

    private static void caseDetect(String name, byte[] data, String expectCharset, String expectText) {
        EncodingDetect.Result r = EncodingDetect.detect(data);
        eq(r.charset, expectCharset, name + ": charset");
        String decoded = EncodingDetect.decode(data, r);
        StringBuilder sb = new StringBuilder(expectText.length());
        for (int i = 0; i < decoded.length(); i++) {
            char c = decoded.charAt(i);
            if (c == '\r') continue;
            sb.append(c);
        }
        eq(sb.toString(), expectText, name + ": decoded text");
    }

    public static void run() {
        caseDetect("utf8", SC.getBytes(StandardCharsets.UTF_8), "UTF-8", SC);
        byte[] bom = new byte[3 + SC.getBytes(StandardCharsets.UTF_8).length];
        bom[0] = (byte) 0xEF;
        bom[1] = (byte) 0xBB;
        bom[2] = (byte) 0xBF;
        System.arraycopy(SC.getBytes(StandardCharsets.UTF_8), 0, bom, 3, bom.length - 3);
        caseDetect("utf8-bom", bom, "UTF-8", SC);

        byte[] le = enc(SC, "UTF-16LE");
        byte[] leBom = new byte[2 + le.length];
        leBom[0] = (byte) 0xFF;
        leBom[1] = (byte) 0xFE;
        System.arraycopy(le, 0, leBom, 2, le.length);
        caseDetect("utf16le", leBom, "UTF-16LE", SC);

        byte[] be = enc(SC, "UTF-16BE");
        byte[] beBom = new byte[2 + be.length];
        beBom[0] = (byte) 0xFE;
        beBom[1] = (byte) 0xFF;
        System.arraycopy(be, 0, beBom, 2, be.length);
        caseDetect("utf16be", beBom, "UTF-16BE", SC);

        caseDetect("gbk", enc(SC, "GBK"), "GB18030", SC);
        caseDetect("gb18030", enc(SC, "GB18030"), "GB18030", SC);
        caseDetect("big5", enc(TRAD, "Big5"), "Big5", TRAD);
        caseDetect("shift_jis", enc(JP, "Shift_JIS"), "Shift_JIS", JP);
        caseDetect("euc-kr", enc(KR, "EUC-KR"), "EUC-KR", KR);
        caseDetect("ascii", "Hello, FreeReader!\nSecond line.\n".getBytes(StandardCharsets.US_ASCII),
                "UTF-8", "Hello, FreeReader!\nSecond line.\n");

        String html = "<html><head><meta charset=\"gbk\"><title>t</title></head><body>中文正文</body></html>";
        caseDetect("meta-gbk", enc(html, "GBK"), "GB18030", html);

        EncodingDetect.Result r = EncodingDetect.detect(new byte[0]);
        check(r != null && r.charset != null, "empty bytes detect no crash");

        // 多字节字符被截断时用 REPLACE 兜底，不抛异常
        byte[] gbk = enc(SC, "GBK");
        byte[] cut = new byte[gbk.length - 1];
        System.arraycopy(gbk, 0, cut, 0, cut.length);
        EncodingDetect.Result r2 = EncodingDetect.detect(cut);
        String s2 = EncodingDetect.decode(cut, r2);
        check(s2.length() >= SC.length() - 2, "truncated gbk decodes without exception");
    }
}
