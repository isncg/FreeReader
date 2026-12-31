package com.freereader.android.core.tests;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.ir.TextRun;
import com.freereader.android.core.text.SentenceSplitter;
import com.freereader.android.core.tts.TtsCatalog;
import com.freereader.android.core.tts.TtsController;
import com.freereader.android.core.tts.TtsAudio;
import com.freereader.android.core.tts.TtsPlayback;
import com.freereader.android.core.tts.TtsTextNormalize;
import com.freereader.android.core.tts.TtsTuning;
import com.freereader.android.core.tts.VoiceCatalog;
import com.freereader.android.core.tts.VoiceScorer;

import java.util.ArrayList;
import java.util.List;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** 朗读断言（纯 Java）：切句规则 + 状态机（跨节/暂停/上下句/看门狗/错误/偏移一致性）。 */
public final class TestTts {

    private TestTts() {
    }

    public static void run() {
        splitterBasics();
        splitterRules();
        splitterLimits();
        splitterInvariants();
        controllerBasic();
        controllerSections();
        controllerPauseResume();
        focusPause();
        previewHandoff();
        controllerPrevNext();
        controllerWatchdogError();
        controllerStartPaused();
        controllerReplay();
        controllerRate();
        tuning();
        controllerPrefetch();
        ttsTextNormalize();
        ttsAudioBuffer();
        controllerEmpty();
        voiceScorer();
        voiceCatalogList();
        ttsCatalogEntries();
        ttsCatalogStates();
    }

    private static void tuning() {
        TtsTuning d = TtsTuning.DEFAULT;
        check(d.rate == 1f && d.noiseScale == 0.667f && d.noiseScaleW == 0.8f
                && d.silenceScale == 0.2f, "original VITS settings");
        TtsTuning clear = TtsTuning.CLEAR;
        check(clear.rate == 0.9f && clear.noiseScale == 0.5f && clear.noiseScaleW == 0.3f
                && clear.silenceScale == 1f, "zh-ll clarity preset");
        for (TtsTuning t : new TtsTuning[]{d, clear}) {
            TtsTuning copy = TtsTuning.fromSliders(t.speedStep(), t.voiceStability(),
                    t.rhythmStability(), t.pauseStep());
            check(copy.rate == t.rate && copy.noiseScale == t.noiseScale
                    && copy.noiseScaleW == t.noiseScaleW && copy.silenceScale == t.silenceScale,
                    "editing without moving sliders preserves exact settings");
        }
        for (int step = 0; step <= 40; step++) {
            TtsTuning t = TtsTuning.fromSliders(step, 500, 700, 9);
            eq(t.speedStep(), step, "speed step round trip");
            TestUtil.near(t.rate, 0.5 + step * 0.05, 0.00001, "speed in 0.05 increments");
            check(t.noiseScale == 0.5f && t.noiseScaleW == 0.3f && t.silenceScale == 1f,
                    "speed independent of stability and pause");
        }
        TtsTuning stable = TtsTuning.fromSliders(0, 1000, 1000, 0);
        check(stable.noiseScale == 0f && stable.noiseScaleW == 0f && stable.silenceScale == 0.1f,
                "higher stability lowers both noise scales");
        TtsTuning bounded = new TtsTuning(9f, -1f, 5f, 0f);
        check(bounded.rate == 2.5f && bounded.noiseScale == 0f && bounded.noiseScaleW == 1f
                && bounded.silenceScale == 0.1f, "safe model parameter bounds");
    }

    // ---------- SentenceSplitter ----------

    private static void checkSlices(String text, List<SentenceSplitter.Sentence> list) {
        int prev = -1;
        for (SentenceSplitter.Sentence s : list) {
            check(s.start >= 0 && s.end > s.start && s.end <= text.length(), "slice in range " + s);
            check(s.start >= prev, "slice ordered " + s);
            String sub = text.substring(s.start, s.end);
            check(!sub.isEmpty(), "slice non-empty");
            check(sub.equals(sub.trim()), "slice trimmed [" + sub + "]");
            for (int i = 0; i < sub.length(); i++) {
                check(sub.charAt(i) != '\n' && sub.charAt(i) != '\r', "slice no newline");
            }
            prev = s.end;
        }
    }

    private static void splitterBasics() {
        List<SentenceSplitter.Sentence> e = SentenceSplitter.split("");
        eq(e.size(), 0, "empty text no sentences");
        eq(SentenceSplitter.split(null).size(), 0, "null text no sentences");
        eq(SentenceSplitter.split("   \n\n  \n").size(), 0, "whitespace only no sentences");

        String t = "今天天气很好，我们决定去郊外的公园散步。孩子们听到后非常高兴，立刻收拾东西准备出发！";
        List<SentenceSplitter.Sentence> l = SentenceSplitter.split(t);
        eq(l.size(), 2, "two long sentences");
        eq(t.substring(l.get(0).start, l.get(0).end), "今天天气很好，我们决定去郊外的公园散步。", "first sentence text");
        eq(t.substring(l.get(1).start, l.get(1).end), "孩子们听到后非常高兴，立刻收拾东西准备出发！", "second sentence text");
        checkSlices(t, l);
    }

    private static void splitterRules() {
        // 收尾引号并入前句
        String t1 = "他说：“我明天再来，你们先吃饭吧。”然后就走了。";
        List<SentenceSplitter.Sentence> l1 = SentenceSplitter.split(t1);
        eq(l1.size(), 2, "quote sentence count");
        eq(t1.substring(l1.get(0).start, l1.get(0).end), "他说：“我明天再来，你们先吃饭吧。”", "closing quote stays in sentence");
        eq(t1.substring(l1.get(1).start, l1.get(1).end), "然后就走了。", "after quote");

        // 小数点不切
        String t2 = "圆周率约等于3.14，这是一个数学常数，大家都很熟悉。";
        eq(SentenceSplitter.split(t2).size(), 1, "decimal point not split");

        // 英文缩写不切
        String t3 = "He met Mr. Smith at 3.30 p.m. and went home.";
        List<SentenceSplitter.Sentence> l3 = SentenceSplitter.split(t3);
        eq(l3.size(), 1, "abbrev not split");
        eq(t3.substring(l3.get(0).start, l3.get(0).end), t3, "abbrev full sentence");

        // 省略号
        String t4 = "他站在门口想了很久很久很久，脑子里一片空白……最后他还是转身离开了那个地方，再也没有回来。";
        List<SentenceSplitter.Sentence> l4 = SentenceSplitter.split(t4);
        check(l4.size() >= 2, "ellipsis splits");
        String s4a = t4.substring(l4.get(0).start, l4.get(0).end);
        check(s4a.endsWith("……"), "ellipsis kept at end [" + s4a + "]");
        String s4b = t4.substring(l4.get(l4.size() - 1).start, l4.get(l4.size() - 1).end);
        check(s4b.startsWith("最后"), "sentence after ellipsis [" + s4b + "]");

        // 换行分段
        String t5 = "第一段文字很长很长很长很长很长很长很长\n第二段文字同样很长很长很长很长很长很长";
        List<SentenceSplitter.Sentence> l5 = SentenceSplitter.split(t5);
        eq(l5.size(), 2, "newline splits paragraphs");
        check(!t5.substring(l5.get(0).start, l5.get(0).end).contains("第二段"), "newline boundary kept");
        checkSlices(t5, l5);

        // 问号+感叹号连用
        String t6 = "你确定明天真的要一个人去那么远的地方吗？！我实在有点不放心。";
        List<SentenceSplitter.Sentence> l6 = SentenceSplitter.split(t6);
        eq(l6.size(), 2, "question-exclamation split");
        check(t6.substring(l6.get(0).start, l6.get(0).end).endsWith("？！"), "repeated terminators kept");

        // 英文句末
        String t7 = "This is the first sentence. This is the second sentence! Is this the third?";
        List<SentenceSplitter.Sentence> l7 = SentenceSplitter.split(t7);
        eq(l7.size(), 3, "english sentences");
        eq(t7.substring(l7.get(1).start, l7.get(1).end), "This is the second sentence!", "english second");

        // 中文分号
        String t8 = "第一句文字很长很长很长很长很长很长；第二句文字同样很长很长很长很长。";
        eq(SentenceSplitter.split(t8).size(), 2, "chinese semicolon split");

        // 短句合并（同段）
        String t9 = "好的。我们明天早上八点在东门见面。";
        List<SentenceSplitter.Sentence> l9 = SentenceSplitter.split(t9);
        eq(l9.size(), 1, "short sentences merged");
        eq(t9.substring(l9.get(0).start, l9.get(0).end), t9, "merged full text");

        // 跨段不合并
        String t10 = "好的。\n我们明天早上八点在东门见面。";
        eq(SentenceSplitter.split(t10).size(), 2, "short sentences across paragraphs not merged");

        // 网址里的点不切
        String t11 = "下载地址是 www.example.com/books 这个站点很好用。";
        eq(SentenceSplitter.split(t11).size(), 1, "url dots not split");
    }

    private static void splitterLimits() {
        String hard = repeat("字", 700);
        List<SentenceSplitter.Sentence> lh = SentenceSplitter.split(hard);
        check(lh.size() >= 3, "hard split count " + lh.size());
        for (SentenceSplitter.Sentence s : lh) {
            check(s.length() <= SentenceSplitter.MAX_CHARS, "hard chunk <= MAX " + s.length());
        }
        int covered = 0;
        for (SentenceSplitter.Sentence s : lh) covered += s.length();
        eq(covered, 700, "hard split covers all chars");
        eq(lh.get(0).start, 0, "hard first starts 0");
        eq(lh.get(lh.size() - 1).end, 700, "hard last ends at length");
        checkSlices(hard, lh);

        String commas = repeat("甲", 100) + "，" + repeat("乙", 100) + "。";
        List<SentenceSplitter.Sentence> lc = SentenceSplitter.split(commas);
        eq(lc.size(), 2, "long sentence cut at comma");
        for (SentenceSplitter.Sentence s : lc) {
            check(s.length() <= SentenceSplitter.SOFT_MAX, "comma chunk <= SOFT_MAX " + s.length());
        }
        eq(commas.substring(lc.get(0).start, lc.get(0).end), repeat("甲", 100) + "，", "first part keeps comma");
        checkSlices(commas, lc);

        // 120–300 有逗号也会在逗号处切；没有标点则整句保留
        String noPunct = repeat("丙", 200);
        List<SentenceSplitter.Sentence> ln = SentenceSplitter.split(noPunct);
        eq(ln.size(), 1, "120..300 without punctuation stays one");
        eq(ln.get(0).length(), 200, "200 char sentence kept");
    }

    private static void splitterInvariants() {
        String t = "第一章 起点\n\n天色渐暗，街道上的路灯一盏接一盏亮起来。"
                + "“你听说了吗？明天城里要办庙会！”小李压低声音说。"
                + "他掏出手机看了一眼：18.5 度，湿度 70%；外面下着雨……"
                + "最后他还是决定先回家，把今天的事情记在笔记本上，明天一早再去问个清楚。";
        List<SentenceSplitter.Sentence> l = SentenceSplitter.split(t);
        check(l.size() >= 4, "mixed text multiple sentences");
        checkSlices(t, l);
        int total = 0;
        for (SentenceSplitter.Sentence s : l) total += s.length();
        check(total <= t.length(), "sentences subset of text");
        for (SentenceSplitter.Sentence s : l) {
            check(s.length() <= SentenceSplitter.MAX_CHARS, "mixed sentence <= MAX");
        }
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    // ---------- TtsController ----------

    private static Book book(String... secTexts) {
        Book b = new Book();
        b.title = "测试书";
        for (String t : secTexts) {
            Section s = new Section();
            s.title = "节";
            if (!t.isEmpty()) {
                Paragraph p = new Paragraph();
                p.inlines.add(new TextRun(t, null));
                s.blocks.add(p);
            }
            s.finish();
            b.sections.add(s);
        }
        return b;
    }

    private static final class FakeSink implements TtsController.Sink {
        final List<String> spoken = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        final List<String> prefetched = new ArrayList<>();
        int stops = 0;

        @Override
        public void speak(String text, String utteranceId) {
            spoken.add(text);
            ids.add(utteranceId);
        }

        @Override
        public void stop() {
            stops++;
        }

        @Override
        public void prefetch(String text) {
            prefetched.add(text);
        }

        String lastText() {
            return spoken.isEmpty() ? "" : spoken.get(spoken.size() - 1);
        }

        String lastId() {
            return ids.isEmpty() ? "" : ids.get(ids.size() - 1);
        }
    }

    private static final class FakeListener implements TtsController.Listener {
        final List<TtsController.State> states = new ArrayList<>();
        final List<String> sentences = new ArrayList<>();
        final List<Integer> starts = new ArrayList<>();
        final List<Integer> ends = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        int finished = 0;

        @Override
        public void onState(TtsController.State state) {
            states.add(state);
        }

        @Override
        public void onSentence(int sectionIndex, int start, int end) {
            sentences.add(sectionIndex + ":" + start + ":" + end);
            starts.add(start);
            ends.add(end);
        }

        @Override
        public void onFinished() {
            finished++;
        }

        @Override
        public void onError(String message) {
            errors.add(message);
        }

        TtsController.State lastState() {
            return states.isEmpty() ? null : states.get(states.size() - 1);
        }

        String lastSentence() {
            return sentences.isEmpty() ? "" : sentences.get(sentences.size() - 1);
        }
    }

    private static void focusPause() {
        FakeSink sink = new FakeSink();
        TtsController c = new TtsController(sink);
        TtsPlayback playback = new TtsPlayback();
        c.start(book("焦点恢复不应覆盖用户主动暂停。"), 0, 0);
        playback.pauseForFocus(c);
        check(c.state() == TtsController.State.PAUSED, "transient loss pauses the book");
        playback.pause(c); // 试听或媒体暂停：即使已经暂停也要撤销自动恢复
        playback.resumeAfterFocus(c);
        check(c.state() == TtsController.State.PAUSED, "explicit pause overrides pending focus gain");
        eq(sink.spoken.size(), 1, "focus gain does not replay after explicit pause");

        c.resume();
        playback.pauseForFocus(c);
        playback.pauseForFocus(c);
        playback.resumeAfterFocus(c);
        playback.resumeAfterFocus(c);
        eq(sink.spoken.size(), 3, "uninterrupted focus pause resumes exactly once");
        playback.pause(c);
        playback.pauseForFocus(c);
        playback.resumeAfterFocus(c);
        check(c.state() == TtsController.State.PAUSED, "manual pause survives focus loss and gain");
    }

    private static void previewHandoff() {
        TtsPlayback playback = new TtsPlayback();
        FakeSink bookSink = new FakeSink();
        TtsController reader = new TtsController(bookSink);
        reader.start(book("正文。"), 0, 0);
        playback.pauseForFocus(reader);
        playback.pause(reader);
        FakeSink sampleSink = new FakeSink();
        TtsController sample = new TtsController(sampleSink);
        sample.startPaused(book("试听。"), 0, 0);
        Runnable loading = sample::stop;
        playback.beginPreview(loading);
        playback.resumeAfterFocus(reader);
        check(reader.state() == TtsController.State.PAUSED, "gain during preview does not start book");
        playback.beforeBookPlayback(); // 媒体 Play，焦点仍在手也必须先取消初始化
        check(sample.state() == TtsController.State.IDLE, "media play cancels pending preview first");
        reader.resume();
        sample.resume(); // 模拟延迟到达的就绪通知
        eq(sampleSink.spoken.size(), 0, "cancelled preview cannot speak after book resumes");

        playback.pause(reader);
        TtsController active = new TtsController(sampleSink);
        active.start(book("试听。"), 0, 0);
        Runnable playing = active::stop;
        playback.beginPreview(playing);
        playback.endPreview(loading); // 旧弹窗迟到的清理不能解除新试听
        playback.beforeBookPlayback();
        check(active.state() == TtsController.State.IDLE, "new book stops active preview first");
        playback.beforeBookPlayback();
        eq(sampleSink.stops, 2, "each preview cancelled only once");

        playback.beginPreview(playing);
        playback.endPreview(playing);
        playback.beforeBookPlayback();
        eq(sampleSink.stops, 2, "dismissed preview is no longer retained");
    }

    private static void controllerBasic() {
        String s0 = "第一句比较长一些的内容在这里写清楚。第二句同样也不短的内容在下面继续写。第三句也在这里结束。";
        Book b = book(s0);
        String flat = b.sections.get(0).flatText;
        List<SentenceSplitter.Sentence> sp = SentenceSplitter.split(flat);
        eq(sp.size(), 3, "three sentences in section");

        FakeSink sink = new FakeSink();
        FakeListener li = new FakeListener();
        TtsController c = new TtsController(sink);
        c.setListener(li);

        c.start(b, 0, 0);
        eq(c.state().name(), "PLAYING", "start playing");
        eq(li.states.size(), 1, "state emitted");
        eq(li.lastState().name(), "PLAYING", "state playing");
        eq(sink.spoken.size(), 1, "first sentence spoken");
        eq(sink.lastText(), flat.substring(sp.get(0).start, sp.get(0).end), "first sentence text");
        eq(c.sentenceStart(), sp.get(0).start, "current sentence start");
        eq(c.sentenceEnd(), sp.get(0).end, "current sentence end");
        eq(li.lastSentence(), "0:" + sp.get(0).start + ":" + sp.get(0).end, "listener sentence 0");

        c.onUtteranceDone(sink.lastId());
        eq(sink.spoken.size(), 2, "second sentence spoken after done");
        eq(sink.lastText(), flat.substring(sp.get(1).start, sp.get(1).end), "second sentence text");
        eq(li.lastSentence(), "0:" + sp.get(1).start + ":" + sp.get(1).end, "listener sentence 1");
        check(!sink.ids.get(0).equals(sink.ids.get(1)), "utterance ids unique");

        // 从中间句的偏移开始
        FakeSink sk2 = new FakeSink();
        TtsController c2 = new TtsController(sk2);
        c2.setListener(new FakeListener());
        c2.start(b, 0, sp.get(1).start + 2);
        eq(sk2.spoken.size(), 1, "start mid sentence speaks once");
        eq(sk2.lastText(), flat.substring(sp.get(1).start, sp.get(1).end), "start mid sentence picks containing");

        // 句间空白（换行）偏移取下一句
        FakeSink sk3 = new FakeSink();
        TtsController c3 = new TtsController(sk3);
        c3.setListener(new FakeListener());
        c3.start(b, 0, sp.get(0).end);
        eq(sk3.lastText(), flat.substring(sp.get(1).start, sp.get(1).end), "offset in gap picks next");

        // 越界偏移取最后一句
        FakeSink sk4 = new FakeSink();
        TtsController c4 = new TtsController(sk4);
        c4.setListener(new FakeListener());
        c4.start(b, 0, 999999);
        eq(sk4.lastText(), flat.substring(sp.get(2).start, sp.get(2).end), "offset beyond end picks last");

        // 读完全书
        FakeSink sk5 = new FakeSink();
        FakeListener li5 = new FakeListener();
        TtsController c5 = new TtsController(sk5);
        c5.setListener(li5);
        c5.start(b, 0, 0);
        c5.onUtteranceDone(sk5.lastId());
        c5.onUtteranceDone(sk5.lastId());
        eq(c5.state().name(), "PLAYING", "still playing on last sentence");
        c5.onUtteranceDone(sk5.lastId());
        eq(c5.state().name(), "IDLE", "idle after book end");
        eq(li5.finished, 1, "finished called once");
        eq(li5.lastState().name(), "IDLE", "idle state emitted");
        eq(sk5.spoken.size(), 3, "no extra speak after end");
    }

    private static void controllerSections() {
        String a = "第一节的第一句比较长一些的内容在这里。第一节的第二句同样也不短的内容在下面。";
        String mid = "";
        String z = "第三节的第一句比较长一些的内容在这里。第三节的第二句同样也不短的内容在下面。";
        Book b = book(a, mid, z);
        List<SentenceSplitter.Sentence> sa = SentenceSplitter.split(b.sections.get(0).flatText);
        List<SentenceSplitter.Sentence> sz = SentenceSplitter.split(b.sections.get(2).flatText);

        FakeSink sink = new FakeSink();
        FakeListener li = new FakeListener();
        TtsController c = new TtsController(sink);
        c.setListener(li);
        c.start(b, 0, 0);
        c.onUtteranceDone(sink.lastId());
        eq(c.sectionIndex(), 0, "still section 0");
        c.onUtteranceDone(sink.lastId());
        eq(c.sectionIndex(), 2, "skips empty section to 2");
        eq(c.state().name(), "PLAYING", "playing into section 2");
        eq(sink.lastText(), b.sections.get(2).flatText.substring(sz.get(0).start, sz.get(0).end), "section 2 first sentence");
        check(li.lastSentence().startsWith("2:"), "listener section 2");

        // 从空节或越界节启动自动落到可读节
        FakeSink sk2 = new FakeSink();
        TtsController c2 = new TtsController(sk2);
        c2.setListener(new FakeListener());
        c2.start(b, 1, 0);
        eq(c2.sectionIndex(), 2, "start from empty section falls to next readable");
        eq(sk2.spoken.size(), 1, "spoke once from readable section");

        // 上一节从节首回到上一可读节末句
        FakeSink sk3 = new FakeSink();
        TtsController c3 = new TtsController(sk3);
        FakeListener li3 = new FakeListener();
        c3.setListener(li3);
        c3.start(b, 2, 0);
        c3.prev();
        eq(c3.sectionIndex(), 0, "prev jumps back over empty section");
        eq(c3.sentenceIndex(), sa.size() - 1, "prev lands on last sentence of prev section");
        eq(sk3.lastText(), b.sections.get(0).flatText.substring(sa.get(sa.size() - 1).start, sa.get(sa.size() - 1).end),
                "prev speaks prev section last sentence");
        // 上一节第一句读了以后继续 done 会回到 section 2？
        c3.next();
        eq(c3.sectionIndex(), 2, "next crosses back to section 2");
    }

    private static void controllerPauseResume() {
        String s0 = "第一句比较长一些的内容在这里写清楚。第二句同样也不短的内容在下面继续写。";
        Book b = book(s0);
        String flat = b.sections.get(0).flatText;
        List<SentenceSplitter.Sentence> sp = SentenceSplitter.split(flat);

        FakeSink sink = new FakeSink();
        FakeListener li = new FakeListener();
        TtsController c = new TtsController(sink);
        c.setListener(li);
        c.start(b, 0, 0);
        String id1 = sink.lastId();
        int stopsBefore = sink.stops;

        c.pause();
        eq(c.state().name(), "PAUSED", "paused state");
        check(sink.stops > stopsBefore, "pause stops engine");
        eq(li.lastState().name(), "PAUSED", "paused state emitted");
        int spokenAfterPause = sink.spoken.size();

        // 暂停后迟到的 onDone 必须被忽略
        c.onUtteranceDone(id1);
        eq(sink.spoken.size(), spokenAfterPause, "stale done ignored while paused");
        eq(c.state().name(), "PAUSED", "still paused");

        c.resume();
        eq(c.state().name(), "PLAYING", "resumed");
        eq(sink.spoken.size(), spokenAfterPause + 1, "resume re-speaks current sentence");
        eq(sink.lastText(), flat.substring(sp.get(0).start, sp.get(0).end), "resume same sentence");
        check(!id1.equals(sink.lastId()), "resume gets new utterance id");
        String id2 = sink.lastId();
        c.onUtteranceDone(sink.lastId());
        eq(sink.spoken.size(), spokenAfterPause + 2, "advances after resume done");
        eq(sink.lastText(), flat.substring(sp.get(1).start, sp.get(1).end), "second sentence after resume");

        // stop
        c.stop();
        eq(c.state().name(), "IDLE", "stop idle");
        int spokenAfterStop = sink.spoken.size();
        c.onUtteranceDone(id2);
        c.onWatchdogTimeout(id2);
        eq(sink.spoken.size(), spokenAfterStop, "stop ignores callbacks");
        // 位置保留，供进度保存使用
        eq(c.sentenceStart(), sp.get(1).start, "position kept after stop");
    }

    private static void controllerPrevNext() {
        String s0 = "第一句比较长一些的内容在这里写清楚。第二句同样也不短的内容在下面继续写。";
        Book b = book(s0);
        String flat = b.sections.get(0).flatText;
        List<SentenceSplitter.Sentence> sp = SentenceSplitter.split(flat);

        FakeSink sink = new FakeSink();
        FakeListener li = new FakeListener();
        TtsController c = new TtsController(sink);
        c.setListener(li);
        c.start(b, 0, 0);
        check(c.next(), "next returns true");
        eq(sink.lastText(), flat.substring(sp.get(1).start, sp.get(1).end), "next moves to second sentence");
        // 末句 next 结束全书
        check(!c.next(), "next at end returns false");
        eq(c.state().name(), "IDLE", "idle at end after next");
        eq(li.finished, 1, "finished after next at end");

        // 暂停状态下上下句只移动位置不朗读
        FakeSink sk2 = new FakeSink();
        FakeListener li2 = new FakeListener();
        TtsController c2 = new TtsController(sk2);
        c2.setListener(li2);
        c2.start(b, 0, 0);
        c2.pause();
        int spoken = sk2.spoken.size();
        check(c2.next(), "next while paused");
        eq(sk2.spoken.size(), spoken, "paused next does not speak");
        eq(c2.sentenceIndex(), 1, "paused next moves cursor");
        eq(li2.lastSentence(), "0:" + sp.get(1).start + ":" + sp.get(1).end, "paused next emits sentence");
        check(c2.prev(), "prev while paused");
        eq(c2.sentenceIndex(), 0, "paused prev moves back");

        // 首句 prev 重读当前句
        FakeSink sk3 = new FakeSink();
        TtsController c3 = new TtsController(sk3);
        c3.setListener(new FakeListener());
        c3.start(b, 0, 0);
        c3.prev();
        eq(sk3.spoken.size(), 2, "prev at start replays");
        eq(sk3.lastText(), flat.substring(sp.get(0).start, sp.get(0).end), "replay same sentence");
    }

    private static void controllerWatchdogError() {
        String s0 = "第一句比较长一些的内容在这里写清楚。第二句同样也不短的内容在下面继续写。";
        Book b = book(s0);
        List<SentenceSplitter.Sentence> sp = SentenceSplitter.split(b.sections.get(0).flatText);

        FakeSink sink = new FakeSink();
        FakeListener li = new FakeListener();
        TtsController c = new TtsController(sink);
        c.setListener(li);
        c.start(b, 0, 0);
        String id1 = sink.lastId();
        c.onWatchdogTimeout("bogus");
        eq(sink.spoken.size(), 1, "bogus watchdog ignored");
        c.onWatchdogTimeout(id1);
        eq(sink.spoken.size(), 2, "watchdog advances to next sentence");
        eq(c.sentenceIndex(), 1, "watchdog cursor moved");
        // 旧 id 的超时忽略
        c.onWatchdogTimeout(id1);
        eq(sink.spoken.size(), 2, "stale watchdog ignored");

        // 错误
        FakeSink sk2 = new FakeSink();
        FakeListener li2 = new FakeListener();
        TtsController c2 = new TtsController(sk2);
        c2.setListener(li2);
        c2.start(b, 0, 0);
        String id = sk2.lastId();
        c2.onUtteranceError("other", "x");
        eq(li2.errors.size(), 0, "error with stale id ignored");
        c2.onUtteranceError(id, "boom");
        eq(li2.errors.size(), 1, "error emitted");
        check(li2.errors.get(0).contains("朗读失败：boom"), "error message [" + li2.errors.get(0) + "]");
        eq(c2.state().name(), "IDLE", "error sets idle");
        eq(c2.sentenceStart(), sp.get(0).start, "error keeps position");
    }

    private static void controllerStartPaused() {
        String s0 = "第一句比较长一些的内容在这里写清楚。第二句同样也不短的内容在下面继续写。";
        Book b = book(s0);
        String flat = b.sections.get(0).flatText;
        java.util.List<SentenceSplitter.Sentence> sp = SentenceSplitter.split(flat);
        FakeSink sink = new FakeSink();
        FakeListener li = new FakeListener();
        TtsController c = new TtsController(sink);
        c.setListener(li);
        c.startPaused(b, 0, sp.get(1).start);
        eq(c.state().name(), "PAUSED", "startPaused state paused");
        eq(sink.spoken.size(), 0, "startPaused does not speak");
        eq(li.lastSentence(), "0:" + sp.get(1).start + ":" + sp.get(1).end, "startPaused emits sentence");
        eq(li.lastState().name(), "PAUSED", "startPaused emits paused state");
        c.resume();
        eq(sink.spoken.size(), 1, "resume after startPaused speaks");
        eq(sink.lastText(), flat.substring(sp.get(1).start, sp.get(1).end), "resume speaks located sentence");
        // 空书仍然报错
        FakeListener li2 = new FakeListener();
        TtsController c2 = new TtsController(new FakeSink());
        c2.setListener(li2);
        c2.startPaused(book(""), 0, 0);
        eq(c2.state().name(), "IDLE", "startPaused empty book idle");
        eq(li2.errors.size(), 1, "startPaused empty book error");
    }

    private static void controllerReplay() {
        String s0 = "第一句比较长一些的内容在这里写清楚。第二句同样也不短的内容在下面继续写。";
        Book b = book(s0);
        String flat = b.sections.get(0).flatText;
        java.util.List<SentenceSplitter.Sentence> sp = SentenceSplitter.split(flat);
        FakeSink sink = new FakeSink();
        FakeListener li = new FakeListener();
        TtsController c = new TtsController(sink);
        c.setListener(li);
        c.start(b, 0, 0);
        String id1 = sink.lastId();
        int sent1 = li.sentences.size();
        check(c.replayCurrent(), "replay returns true while playing");
        eq(sink.spoken.size(), 2, "replay re-speaks current sentence");
        eq(sink.lastText(), flat.substring(sp.get(0).start, sp.get(0).end), "replay same text");
        check(!id1.equals(sink.lastId()), "replay uses new utterance id");
        eq(c.sentenceIndex(), 0, "replay keeps cursor");
        eq(li.sentences.size(), sent1 + 1, "replay re-emits sentence");
        // 旧 id 的 done 被忽略
        c.onUtteranceDone(id1);
        eq(sink.spoken.size(), 2, "stale id after replay ignored");

        // 暂停态 replay：只重发高亮不发语音
        c.pause();
        int spoken = sink.spoken.size();
        check(c.replayCurrent(), "replay returns true while paused");
        eq(sink.spoken.size(), spoken, "paused replay does not speak");
        eq(c.state().name(), "PAUSED", "paused replay keeps paused");

        c.stop();
        check(!c.replayCurrent(), "replay false when idle");
    }

    private static void controllerRate() {
        FakeSink sink = new FakeSink();
        TtsController c = new TtsController(sink);
        c.setListener(new FakeListener());
        near(c.rate(), 1.0, 0.001, "default rate 1.0");
        eq(c.setRate(1.4f) == 1.4f ? 1 : 0, 1, "set rate 1.4");
        check(c.setRate(0.1f) == TtsController.MIN_RATE, "rate clamped low");
        check(c.setRate(9f) == TtsController.MAX_RATE, "rate clamped high");
        check(c.setRate(Float.NaN) <= TtsController.MAX_RATE, "nan rate ignored");
    }

    private static void controllerPrefetch() {
        String sec0 = "第一句比较长一些的内容在这里写清楚。第二句同样也不短的内容在下面继续写。第三句也在这里结束了。";
        String sec1 = "下一节的第一句话也足够长可以读出来。";
        Book b = book(sec0, sec1);
        String flat0 = b.sections.get(0).flatText;
        String flat1 = b.sections.get(1).flatText;
        List<SentenceSplitter.Sentence> sp0 = SentenceSplitter.split(flat0);
        List<SentenceSplitter.Sentence> sp1 = SentenceSplitter.split(flat1);
        eq(sp0.size(), 3, "sec0 has three sentences");
        eq(sp1.size(), 1, "sec1 has one sentence");
        String s0a = flat0.substring(sp0.get(0).start, sp0.get(0).end);
        String s0b = flat0.substring(sp0.get(1).start, sp0.get(1).end);
        String s0c = flat0.substring(sp0.get(2).start, sp0.get(2).end);
        String s1a = flat1.substring(sp1.get(0).start, sp1.get(0).end);

        FakeSink sink = new FakeSink();
        TtsController c = new TtsController(sink);
        c.setListener(new FakeListener());

        c.start(b, 0, 0);
        eq(sink.spoken.size(), 1, "prefetch: first sentence spoken");
        eq(sink.spoken.get(0), s0a, "prefetch: first text");
        eq(sink.prefetched.size(), 2, "prefetch: two sentences prefetched after speak");
        eq(sink.prefetched.get(0), s0b, "prefetch: next sentence in same section");
        eq(sink.prefetched.get(1), s0c, "prefetch: second next in same section");

        // 第一句念完 → 第二句 speak，同时预读 [s0c, s1a]
        c.onUtteranceDone(sink.lastId());
        eq(sink.spoken.size(), 2, "prefetch: second sentence spoken");
        eq(sink.spoken.get(1), s0b, "prefetch: second text");
        eq(sink.prefetched.size(), 4, "prefetch: two more prefetched");
        eq(sink.prefetched.get(2), s0c, "prefetch: prefetch s0c again");
        eq(sink.prefetched.get(3), s1a, "prefetch: then next section first sentence");

        // 第二句念完 → 第三句 speak，只剩下一节一句可预读
        c.onUtteranceDone(sink.lastId());
        eq(sink.spoken.size(), 3, "prefetch: third sentence spoken");
        eq(sink.spoken.get(2), s0c, "prefetch: third text");
        eq(sink.prefetched.size(), 5, "prefetch: one more prefetched");
        eq(sink.prefetched.get(4), s1a, "prefetch: s1a only");

        // 节末最后一句念完 → 换节，书末没有下一句（不再 prefetch）
        c.onUtteranceDone(sink.lastId());
        eq(sink.spoken.size(), 4, "prefetch: section changed speak");
        eq(sink.spoken.get(3), s1a, "prefetch: next section text spoken");
        eq(sink.prefetched.size(), 5, "prefetch: no next after book end");

        // 暂停态不预读
        FakeSink sk2 = new FakeSink();
        TtsController c2 = new TtsController(sk2);
        c2.setListener(new FakeListener());
        c2.startPaused(b, 0, 0);
        eq(sk2.spoken.size(), 0, "paused: no speak");
        eq(sk2.prefetched.size(), 0, "paused: no prefetch");

        // 下一句按钮也会预读
        FakeSink sk3 = new FakeSink();
        TtsController c3 = new TtsController(sk3);
        c3.setListener(new FakeListener());
        c3.start(b, 0, 0);
        c3.next();
        eq(sk3.spoken.size(), 2, "next: second sentence spoken");
        eq(sk3.prefetched.get(sk3.prefetched.size() - 1), s1a, "next: prefetch follows cursor");
    }

    private static void ttsTextNormalize() {
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize(null), "", "normalize null");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize(""), "", "normalize empty");
        String zh = "今天天气很好，我们去公园。他说：“好！”";
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize(zh), zh, "chinese punctuation untouched");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("Hello 123, ok."), "Hello 123, ok.", "ascii untouched");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("２０２６年"), "2026年", "fullwidth digits");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("ＡＢＣ　全角，５０％"), "ABC 全角，50%",
                "fullwidth letters space percent, chinese comma kept");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("第４２页，价格３．５元"), "第42页，价格3.5元",
                "mixed fullwidth digits and decimal point");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("他说：“５０＋５＝５５！？”"), "他说：“50加5=55！？”",
                "fullwidth operators: + becomes 加, chinese quotes/question kept");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("3+5"), "3加5", "ascii plus becomes 加");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("C++语言"), "C加加语言", "double plus");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("Hello 123, ok."), "Hello 123, ok.", "ascii untouched (no plus)");

        eq(com.freereader.android.core.tts.TtsTextNormalize.spellLatin(null), "", "spellLatin null");
        eq(com.freereader.android.core.tts.TtsTextNormalize.spellLatin(""), "", "spellLatin empty");
        eq(com.freereader.android.core.tts.TtsTextNormalize.spellLatin("，。123"), "，。123", "spellLatin non-letters untouched");
        eq(com.freereader.android.core.tts.TtsTextNormalize.spellLatin("A4纸"), "诶4纸", "spellLatin A before digit");
        eq(com.freereader.android.core.tts.TtsTextNormalize.spellLatin("F1赛车"), "艾夫1赛车", "spellLatin F before digit");
        eq(com.freereader.android.core.tts.TtsTextNormalize.spellLatin("GDP"), "吉迪皮", "spellLatin GDP");
        eq(com.freereader.android.core.tts.TtsTextNormalize.spellLatin("iPhone"),
                com.freereader.android.core.tts.TtsTextNormalize.LETTER_READINGS[8]
                        + com.freereader.android.core.tts.TtsTextNormalize.LETTER_READINGS[15]
                        + com.freereader.android.core.tts.TtsTextNormalize.LETTER_READINGS[7]
                        + com.freereader.android.core.tts.TtsTextNormalize.LETTER_READINGS[14]
                        + com.freereader.android.core.tts.TtsTextNormalize.LETTER_READINGS[13]
                        + com.freereader.android.core.tts.TtsTextNormalize.LETTER_READINGS[4],
                "spellLatin mixed case word");
        eq(com.freereader.android.core.tts.TtsTextNormalize.LETTER_READINGS.length, 26, "26 letter readings");
        // 罗马数字 / 带圈数字 → 中文数字
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("第Ⅳ章"), "第四章", "roman Ⅳ in heading");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("Ⅰ、Ⅱ、Ⅲ"), "一、二、三", "roman list 1-3");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("ⅳ"), "四", "lowercase roman");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("Ⅻ"), "十二", "roman 12");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("ⅩⅣ"), "十四", "roman composite chars 10+4");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("ⅬⅭⅮⅯ"), "五十一百五百一千", "roman 50/100/500/1000");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("①首先 ②其次"), "一首先 二其次", "circled numbers");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("⑴⑵⒈⒛"), "一二一二十", "parenthesized/dotted numbers");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("⓪"), "零", "circled zero");
        eq(com.freereader.android.core.tts.TtsTextNormalize.normalize("普通中文没有数字"), "普通中文没有数字", "plain chinese untouched 2");

        // 空格：紧挨汉字的空白不能留下来（前端把空格当空格 token 念出一个音节）
        eq(TtsTextNormalize.stripSpaces(null), "", "stripSpaces null");
        eq(TtsTextNormalize.stripSpaces(""), "", "stripSpaces empty");
        eq(TtsTextNormalize.stripSpaces("   \u3000\t "), "", "stripSpaces only spaces");
        eq(TtsTextNormalize.stripSpaces("第5章 墨大夫"), "第5章墨大夫", "strip space between chinese");
        eq(TtsTextNormalize.stripSpaces("第5章\u3000墨大夫"), "第5章墨大夫", "strip ideographic space");
        eq(TtsTextNormalize.stripSpaces("第5章 山边小村"), "第5章山边小村", "chapter heading space removed");
        eq(TtsTextNormalize.stripSpaces("  第5章   墨大夫  "), "第5章墨大夫", "collapse and trim around chinese");
        eq(TtsTextNormalize.stripSpaces("一 二 三"), "一二三", "strip all inner spaces");
        eq(TtsTextNormalize.stripSpaces("hello world"), "hello world", "english space kept");
        eq(TtsTextNormalize.stripSpaces("hello   world"), "hello world", "english spaces collapsed");
        eq(TtsTextNormalize.stripSpaces("hello 世界"), "hello世界", "space next to chinese removed");
        eq(TtsTextNormalize.stripSpaces("世界 hello"), "世界hello", "space before english removed");
        eq(TtsTextNormalize.stripSpaces("3 5"), "3 5", "digits space kept");
        eq(TtsTextNormalize.stripSpaces("2026 年"), "2026年", "space before chinese after digits removed");
        eq(TtsTextNormalize.stripSpaces("他说：“ 好 ”"), "他说：“好”", "spaces next to chinese punctuation removed");

        // prepare：normalize →（纯中文）spellLatin → stripSpaces
        eq(TtsTextNormalize.prepare(null, true), "", "prepare null");
        eq(TtsTextNormalize.prepare("第５章　墨大夫", true), "第5章墨大夫", "prepare fullwidth + ideographic space");
        eq(TtsTextNormalize.prepare("第5章 山边小村", false), "第5章山边小村", "prepare non-zhOnly still strips chinese spaces");
        eq(TtsTextNormalize.prepare("hello world", false), "hello world", "prepare melo keeps english space");
        eq(TtsTextNormalize.prepare("A B", true), TtsTextNormalize.LETTER_READINGS[0] + TtsTextNormalize.LETTER_READINGS[1],
                "prepare zhOnly spelled letters no space");
        eq(TtsTextNormalize.prepare("第Ⅳ章 开始", true), "第四章开始", "prepare roman + space");
        eq(TtsTextNormalize.prepare("2+3 等于 5", true), "2加3等于5", "prepare plus and spaces");
    }

    private static void ttsAudioBuffer() {
        // 缓冲区帧数 = max(minBufferSize*2, 50ms)，至少 1 帧
        eq(TtsAudio.bufferFrames(16000, 0), 800, "16k 50ms floor");
        eq(TtsAudio.bufferFrames(22050, 0), 1102, "22.05k 50ms floor");
        eq(TtsAudio.bufferFrames(44100, 0), 2205, "44.1k 50ms floor");
        eq(TtsAudio.bufferFrames(16000, 4000), 2000, "minBuffer*2 wins over floor");
        eq(TtsAudio.bufferFrames(16000, -1), 800, "negative minBuffer falls back to floor");
        eq(TtsAudio.bufferFrames(0, 0), 1, "zero sample rate clamps");
        eq(TtsAudio.bufferFrames(1, 0), 1, "tiny sample rate at least 1 frame");

        // 短句补静音凑满一个缓冲区（0.39s 的「墨老！」6295 采样 < 16000 采样率下的缓冲区）
        float[] shortClip = new float[]{0.5f, -0.25f, 0.125f};
        float[] padded = TtsAudio.padToBuffer(shortClip, 800);
        eq(padded.length, 800, "short clip padded to buffer frames");
        check(padded[0] == 0.5f && padded[1] == -0.25f && padded[2] == 0.125f, "padded keeps samples");
        check(padded[3] == 0f && padded[799] == 0f, "padded tail is silence");

        // 够长的不动（同一引用）
        float[] longClip = new float[2000];
        check(TtsAudio.padToBuffer(longClip, 800) == longClip, "long clip returned as is");
        float[] exact = new float[800];
        check(TtsAudio.padToBuffer(exact, 800) == exact, "exact length returned as is");
        eq(TtsAudio.padToBuffer(null, 64).length, 64, "null samples padded with silence");
        eq(TtsAudio.padToBuffer(new float[3], 3).length, 3, "buffer of 0 padding keeps clip");
        eq(TtsAudio.padToBuffer(shortClip, 0).length, 3, "zero buffer frames no pad");
    }

    private static void controllerEmpty() {
        Book empty = book("");
        FakeSink sink = new FakeSink();
        FakeListener li = new FakeListener();
        TtsController c = new TtsController(sink);
        c.setListener(li);
        c.start(empty, 0, 0);
        eq(c.state().name(), "IDLE", "empty book idle");
        eq(sink.spoken.size(), 0, "empty book no speak");
        eq(li.errors.size(), 1, "empty book error");
        check(li.errors.get(0).contains("没有可朗读的内容"), "empty book message [" + li.errors.get(0) + "]");

        FakeSink sink2 = new FakeSink();
        FakeListener li2 = new FakeListener();
        TtsController c2 = new TtsController(sink2);
        c2.setListener(li2);
        c2.start(null, 0, 0);
        eq(c2.state().name(), "IDLE", "null book idle");
        eq(li2.errors.size(), 1, "null book error");
    }

    private static void voiceScorer() {
        eq(VoiceScorer.score("en", "US", "en_US", 400, 300), VoiceScorer.NOT_CHINESE, "non-zh not scored");
        eq(VoiceScorer.score(null, null, null, 0, 0), VoiceScorer.NOT_CHINESE, "null lang not scored");
        int hans = VoiceScorer.score("zh", "", " zh__#Hans", 300, 300);
        int plain = VoiceScorer.score("zh", "", " zh", 300, 300);
        int hant = VoiceScorer.score("zh", "", " zh__#Hant", 300, 300);
        check(hans > plain, "Hans preferred over plain zh");
        check(plain > hant, "plain zh preferred over Hant");
        int cn = VoiceScorer.score("zh", "CN", "zh_CN", 300, 300);
        int tw = VoiceScorer.score("zh", "TW", "zh_TW", 300, 300);
        check(cn > tw, "CN preferred over TW");
        int qHigh = VoiceScorer.score("zh", "CN", "zh_CN", 500, 300);
        int qLow = VoiceScorer.score("zh", "CN", "zh_CN", 100, 300);
        check(qHigh > qLow, "higher quality wins");
        int latFast = VoiceScorer.score("zh", "CN", "zh_CN", 300, 100);
        int latSlow = VoiceScorer.score("zh", "CN", "zh_CN", 300, 500);
        check(latFast > latSlow, "lower latency wins at same quality");
        // vivo 真实三条：zh(#Hans) / zh(无标记) / zh(#Hant) → 应升序排成 Hans 优先
        int vividHans = VoiceScorer.score("zh", "", " zh__#Hans", 300, 300);
        int vivoPlain = VoiceScorer.score("zh", "", " zh", 300, 300);
        int vivoHant = VoiceScorer.score("zh", "", " zh__#Hant", 300, 300);
        check(vividHans > vivoPlain && vivoPlain > vivoHant, "vivo three voices ordered Hans > plain > Hant");
    }

    private static void voiceCatalogList() {
        List<String> none = new ArrayList<>();
        eq(VoiceCatalog.effectiveModel("", none), "", "no downloaded model -> empty");
        eq(VoiceCatalog.effectiveModel(null, none), "", "null pref no downloaded -> empty");
        eq(VoiceCatalog.effectiveModel("vits-zh-hf-fanchen-C", none), "", "pref not downloaded -> empty");

        List<String> haveOne = new ArrayList<>();
        haveOne.add("vits-zh-hf-fanchen-C");
        eq(VoiceCatalog.effectiveModel("", haveOne), "vits-zh-hf-fanchen-C", "auto picks the only downloaded model");
        eq(VoiceCatalog.effectiveModel("vits-zh-hf-fanchen-C", haveOne), "vits-zh-hf-fanchen-C", "pref hit");
        eq(VoiceCatalog.effectiveModel("vits-zh-hf-doom", haveOne), "vits-zh-hf-fanchen-C",
                "pref not downloaded falls back to downloaded");
        List<String> haveTwo = new ArrayList<>();
        haveTwo.add("vits-zh-hf-doom");
        haveTwo.add("matcha-icefall-zh-baker");
        eq(VoiceCatalog.effectiveModel("", haveTwo), "matcha-icefall-zh-baker",
                "auto uses catalog order (baker before doom)");
        eq(VoiceCatalog.effectiveModel("vits-zh-hf-doom", haveTwo), "vits-zh-hf-doom", "pref survives");

        List<TtsCatalog.Entry> all = TtsCatalog.all();
        List<VoiceCatalog.Row> rows = VoiceCatalog.rows(haveTwo, "vits-zh-hf-doom");
        eq(rows.size(), all.size(), "one row per catalog entry");
        int downloaded = 0;
        int active = 0;
        for (VoiceCatalog.Row r : rows) {
            if (r.downloaded) downloaded++;
            if (r.active) active++;
            check(r.entry != null, "row has entry");
            check(r.label() != null && !r.label().isEmpty(), "row label non-empty");
        }
        eq(downloaded, 2, "two rows downloaded");
        eq(active, 1, "exactly one row active");
        check(VoiceCatalog.enabled(TtsCatalog.find("vits-zh-hf-doom"), "vits-zh-hf-doom", true), "enabled when active+downloaded");
        check(!VoiceCatalog.enabled(TtsCatalog.find("vits-zh-hf-doom"), "vits-zh-hf-doom", false), "not enabled when not downloaded");
        check(!VoiceCatalog.enabled(TtsCatalog.find("vits-zh-hf-echo"), "vits-zh-hf-doom", true), "not enabled when not active");
        check(!VoiceCatalog.enabled(null, "vits-zh-hf-doom", true), "null entry not enabled");
        for (VoiceCatalog.Row r : rows) {
            if (r.active) eq(r.stateLabel(), "使用中", "active row label");
            else if (r.downloaded) eq(r.stateLabel(), "已下载", "downloaded row label");
            else eq(r.stateLabel(), "未下载", "none row label");
        }
        long exp = TtsCatalog.find("vits-zh-hf-fanchen-C").sizeBytes;
        check(VoiceCatalog.downloadStatus(true, TtsCatalog.ST_NONE, 0, 0, exp).startsWith("已下载（"),
                "downloaded overrides state");
        eq(VoiceCatalog.downloadStatus(false, TtsCatalog.ST_FAILED, 0, 0, exp), "下载失败", "failed passthrough");
    }

    private static void ttsCatalogEntries() {
        List<TtsCatalog.Entry> all = TtsCatalog.all();
        eq(all.size(), 17, "catalog has 17 model-data voices");
        int recommended = 0;
        boolean seenNonRec = false;
        long lastSize = -1;
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (TtsCatalog.Entry e : all) {
            check(ids.add(e.id), "unique id " + e.id);
            check(e.name != null && !e.name.isEmpty(), "name non-empty " + e.id);
            check(e.detail != null && !e.detail.isEmpty(), "detail non-empty " + e.id);
            check("vits".equals(e.kind) || "matcha".equals(e.kind), "kind valid " + e.id);
            check(e.modelFile != null && e.modelFile.endsWith(".onnx"), "model file onnx " + e.id);
            eq(e.lexiconFile, "lexicon.txt", "lexicon " + e.id);
            eq(e.tokensFile, "tokens.txt", "tokens " + e.id);
            if ("matcha".equals(e.kind)) {
                check(e.vocoderFile.startsWith("vocos-") && e.vocoderFile.endsWith(".onnx"), "matcha vocoder " + e.id);
            } else {
                eq(e.vocoderFile, "", "vits has no vocoder " + e.id);
            }
            check(!e.files.isEmpty(), "files non-empty " + e.id);
            long sum = 0;
            boolean hasModel = false, hasTokens = false, hasLexicon = false, hasVocoder = false;
            java.util.HashSet<String> paths = new java.util.HashSet<>();
            for (TtsCatalog.FileSpec f : e.files) {
                check(paths.add(f.relPath), "unique file " + e.id + "/" + f.relPath);
                check(f.sizeBytes > 0, "file size positive " + e.id + "/" + f.relPath);
                check(f.sizeBytes <= TtsCatalog.MAX_FILE_BYTES, "file under max bytes " + e.id + "/" + f.relPath);
                check(f.url != null && f.url.startsWith("https://"), "file url https " + e.id + "/" + f.relPath);
                check(!f.relPath.startsWith("espeak-ng-data"), "no espeak data " + e.id);
                check(!f.relPath.startsWith("dict/"), "no jieba dict " + e.id);
                sum += f.sizeBytes;
                if (f.relPath.equals(e.modelFile)) hasModel = true;
                if (f.relPath.equals(e.tokensFile)) hasTokens = true;
                if (f.relPath.equals(e.lexiconFile)) hasLexicon = true;
                if (f.relPath.equals(e.vocoderFile)) hasVocoder = true;
                if (f.relPath.startsWith("vits-zh-hf-") || f.relPath.startsWith("sherpa-onnx-") || f.relPath.contains("/")) {
                    // 文件名里可能带模型目录前缀的情况只在 URL 里出现，relPath 不应含 /（模型文件都在目录根）
                    check(!f.relPath.contains("/"), "no nested rel path " + e.id + "/" + f.relPath);
                }
            }
            eq(sum, e.sizeBytes, "entry size is sum of files " + e.id);
            check(hasModel, "manifest has model file " + e.id);
            check(hasTokens, "manifest has tokens " + e.id);
            check(hasLexicon, "manifest has lexicon " + e.id);
            if ("matcha".equals(e.kind)) check(hasVocoder, "matcha manifest has vocoder " + e.id);
            if (e.ruleFsts != null && !e.ruleFsts.isEmpty()) {
                for (String fst : e.ruleFsts.split(",")) {
                    check(paths.contains(fst), "rule fst in manifest " + e.id + "/" + fst);
                }
            }
            check(e.sizeBytes > 50L * 1024 * 1024, "size sane " + e.id);
            if (e.recommended) {
                recommended++;
                check(!seenNonRec, "recommended entries come first");
            } else {
                seenNonRec = true;
                check(e.sizeBytes >= lastSize, "rest sorted by size ascending");
                lastSize = e.sizeBytes;
            }
            check(e.sizeLabel().endsWith(" MB"), "size label MB " + e.id);
            check(e.license != null && !e.license.isEmpty(), "license annotated " + e.id);
            check(e.sourceUrl != null && e.sourceUrl.startsWith("https://") && e.sourceUrl.endsWith(e.id),
                    "source url points at model repo " + e.id);
            check(TtsCatalog.find(e.id) == e, "find by id " + e.id);
        }
        check(TtsCatalog.find("vits-zh-hf-echo").license.contains("未声明"), "community model marked undeclared");
        check(TtsCatalog.find("vits-melo-tts-zh_en").license.contains("MIT"), "melo marked MIT");
        check(TtsCatalog.find("matcha-icefall-zh-baker").license.contains("icefall"), "matcha marked icefall");
        eq(recommended, 3, "three recommended entries");
        check(TtsCatalog.find("nope") == null, "unknown id null");
        check(TtsCatalog.find(null) == null, "null id null");
        eq(TtsCatalog.sizeLabel(90212848L), "86.0 MB", "size label 86.0 MB");
        eq(TtsCatalog.sizeLabel(1024L * 1024L), "1.0 MB", "size label 1.0 MB");
        eq(TtsCatalog.sizeLabel(512L * 1024L), "512 KB", "size label KB");
        eq(TtsCatalog.sizeLabel(0), "0 MB", "size label zero");
        check(TtsCatalog.looksComplete(90212848L, 90212848L), "complete file matches size");
        check(!TtsCatalog.looksComplete(90212847L, 90212848L), "short file incomplete");
        check(!TtsCatalog.looksComplete(0, 90212848L), "zero file incomplete");
        check(!TtsCatalog.looksComplete(100, 0), "unknown expected not complete");
        TtsCatalog.Entry c = TtsCatalog.find("vits-zh-hf-fanchen-C");
        check(c.files.size() == 6, "fanchen-C has 6 files (incl number.fst)");
        check(c.ruleFsts.equals("phone.fst,date.fst,number.fst"), "fanchen-C rule fsts incl number");
        TtsCatalog.Entry melo = TtsCatalog.find("vits-melo-tts-zh_en");
        eq(melo.ruleFsts, "phone.fst,date.fst,number.fst", "melo rule fsts incl number");
        boolean meloHasNumber = false;
        for (TtsCatalog.FileSpec f : melo.files) {
            if (f.relPath.equals("number.fst") && f.sizeBytes == 64482L) meloHasNumber = true;
        }
        check(meloHasNumber, "melo manifest has number.fst 64482");
        TtsCatalog.Entry baker = TtsCatalog.find("matcha-icefall-zh-baker");
        eq(baker.kind, "matcha", "baker is matcha");
        eq(baker.vocoderFile, "vocos-22khz-univ.onnx", "baker vocoder");
        eq(baker.ruleFsts, "phone.fst,date.fst,number.fst", "baker rule fsts");
        int zhOnlyCount = 0;
        for (TtsCatalog.Entry e : all) if (e.zhOnly) zhOnlyCount++;
        eq(zhOnlyCount, 15, "15 zh-only entries (english spelled as letters)");
        check(baker.zhOnly, "baker is zh-only");
        check(TtsCatalog.find("vits-zh-hf-fanchen-C").zhOnly, "fanchen-C zh-only");
        check(!TtsCatalog.find("vits-melo-tts-zh_en").zhOnly, "melo supports english");
        check(!TtsCatalog.find("matcha-icefall-zh-en").zhOnly, "matcha zh-en supports english");
        check(baker.detail.contains("字母读音"), "zh-only detail mentions letter readings");
    }

    private static void ttsCatalogStates() {
        long size = 90212848L;
        String none = TtsCatalog.downloadStatusText(TtsCatalog.ST_NONE, 0, 0, size);
        eq(none, "未下载（约 86.0 MB）", "none status");
        String dl = TtsCatalog.downloadStatusText(TtsCatalog.ST_DOWNLOADING, size / 2, size, size);
        check(dl.startsWith("下载中 50%"), "downloading pct " + dl);
        check(dl.contains("43.0 MB / 86.0 MB"), "downloading bytes " + dl);
        String dlUnknown = TtsCatalog.downloadStatusText(TtsCatalog.ST_DOWNLOADING, size / 4, -1, size);
        check(dlUnknown.contains("25%"), "downloading unknown total uses expected size " + dlUnknown);
        eq(TtsCatalog.downloadStatusText(TtsCatalog.ST_DOWNLOADED, size, size, size), "已下载（86.0 MB）", "downloaded status");
        eq(TtsCatalog.downloadStatusText(TtsCatalog.ST_FAILED, 0, 0, size), "下载失败", "failed status");
        eq(TtsCatalog.enabledStatusText(true), "使用中", "enabled status");
        eq(TtsCatalog.enabledStatusText(false), "未启用", "not enabled status");
    }

    private static void near(double a, double b, double tol, String msg) {
        TestUtil.near(a, b, tol, msg);
    }
}