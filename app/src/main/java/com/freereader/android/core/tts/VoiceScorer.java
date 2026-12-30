package com.freereader.android.core.tts;

/**
 * 朗读音色评分（纯 Java，可 JVM 断言）：只评中文语音，简化字优先于无标记优先于繁体；
 * 其次音质高、时延低优先。系统 TTS 引擎的 Voice 里 locale 形如 zh__#Hans / zh__#Hant / zh，
 * 由调用方把 script 与 locale.toString() 拼进去一起判断。
 */
public final class VoiceScorer {

    public static final int NOT_CHINESE = Integer.MIN_VALUE;

    private VoiceScorer() {
    }

    public static int score(String language, String country, String scriptOrLocale, int quality, int latency) {
        if (language == null || !"zh".equals(language)) return NOT_CHINESE;
        String c = country == null ? "" : country;
        String s = scriptOrLocale == null ? "" : scriptOrLocale;
        int base;
        boolean hans = s.contains("Hans") || "CN".equals(c) || "SG".equals(c);
        boolean hant = s.contains("Hant") || "TW".equals(c) || "HK".equals(c);
        if (hans) base = 10000;
        else if (hant) base = 2000;
        else base = 5000;
        return base + quality + (600 - latency);
    }
}
