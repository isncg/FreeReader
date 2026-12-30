package com.freereader.android.core.tts;

import com.freereader.android.core.ir.Book;
import com.freereader.android.core.text.SentenceSplitter;

import java.util.ArrayList;
import java.util.List;

/**
 * 朗读状态机（纯 Java，可 JVM 断言）：当前节 → 切句 → 逐句交给 Sink（Android 侧是系统 TextToSpeech）。
 * 已拍板的三件事在这里落地：
 *  - 手动翻页不影响朗读：控制器只认自己的 (sectionIndex, 句子游标)，完全不认识页面；
 *  - 句级高亮：每句开始时通知监听者 (sectionIndex, start, end)，start 同时是进度锚点；
 *  - 连续朗读：一句 onDone（或看门狗超时）自动下一句，读完一节自动跳到下一可读节，空节跳过。
 *
 * 同一时刻只排一句（Sink 用 QUEUE_FLUSH），暂停/上一句/下一句/跳转都不会留下旧队列。
 */
public final class TtsController {

    public interface Sink {
        void speak(String text, String utteranceId);

        void stop();

        /** 预读下一句（可选）：在念完当前句之前先用空闲时间合成下一句，减少句间停顿。 */
        default void prefetch(String text) {
        }
    }

    public enum State {
        IDLE, PLAYING, PAUSED
    }

    public interface Listener {
        void onState(State state);

        /** 当前句：sectionIndex + section.flatText 偏移 [start,end)。PAUSED 下上一句/下一句也会发。 */
        void onSentence(int sectionIndex, int start, int end);

        /** 全书读完了（状态已回到 IDLE）。 */
        void onFinished();

        /** 引擎错误 / 没有可朗读的内容等；状态已回到 IDLE。 */
        void onError(String message);
    }

    public static final float MIN_RATE = 0.5f;
    public static final float MAX_RATE = 2.5f;

    private final Sink sink;
    private Listener listener;
    private Book book;
    private State state = State.IDLE;
    private float rate = 1.0f;

    private int sectionIndex = -1;
    private List<SentenceSplitter.Sentence> sentences = new ArrayList<>();
    private int sentenceIndex = 0;
    private String currentUtteranceId = "";
    private int seq = 0;

    public TtsController(Sink sink) {
        this.sink = sink;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public State state() {
        return state;
    }

    public float rate() {
        return rate;
    }

    public float setRate(float r) {
        if (Float.isNaN(r)) return rate;
        rate = Math.max(MIN_RATE, Math.min(MAX_RATE, r));
        return rate;
    }

    public Book book() {
        return book;
    }

    public int sectionIndex() {
        return sectionIndex;
    }

    public int sentenceIndex() {
        return sentenceIndex;
    }

    public int sentenceStart() {
        SentenceSplitter.Sentence s = cur();
        return s == null ? 0 : s.start;
    }

    public int sentenceEnd() {
        SentenceSplitter.Sentence s = cur();
        return s == null ? 0 : s.end;
    }

    public String currentUtteranceId() {
        return currentUtteranceId;
    }

    // ---------- 控制 ----------

    /** 从 (secIdx, offset) 开始朗读：取包含 offset 的那一句；offset 在句间空白取下一句，越界取最后一句。 */
    public void start(Book b, int secIdx, int offset) {
        startInternal(b, secIdx, offset, false);
    }

    /** 定位到 (secIdx, offset) 但不发声（暂停态）：用于切换引擎/音色后保持暂停。 */
    public void startPaused(Book b, int secIdx, int offset) {
        startInternal(b, secIdx, offset, true);
    }

    private void startInternal(Book b, int secIdx, int offset, boolean paused) {
        if (b == null || b.sections.isEmpty()) {
            fail("这本书没有可朗读的内容");
            return;
        }
        book = b;
        int si = Math.max(0, Math.min(secIdx, b.sections.size() - 1));
        si = firstReadableWithText(si, 1);
        if (si < 0) {
            fail("这本书没有可朗读的内容");
            return;
        }
        if (!loadSection(si)) {
            fail("这一节没有可朗读的文字");
            return;
        }
        sectionIndex = si;
        sentenceIndex = sentenceContaining(offset);
        state = paused ? State.PAUSED : State.PLAYING;
        fireState();
        announceAndSpeak();
    }

    public void pause() {
        if (state != State.PLAYING) return;
        sink.stop();
        currentUtteranceId = "";
        state = State.PAUSED;
        fireState();
    }

    /** 继续朗读当前句（引擎 stop 后无法从句中续，从句首重读）。 */
    public void resume() {
        if (state != State.PAUSED) return;
        state = State.PLAYING;
        fireState();
        announceAndSpeak();
    }

    public void stop() {
        boolean active = state != State.IDLE;
        sink.stop();
        currentUtteranceId = "";
        state = State.IDLE;
        if (active) fireState();
    }

    /** 下一句（跨节自动换节）；到全书末尾返回 false 并 finish。暂停状态只移动位置不朗读。 */
    public boolean next() {
        if (state == State.IDLE || book == null) return false;
        sink.stop();
        currentUtteranceId = "";
        if (sentenceIndex + 1 < sentences.size()) {
            sentenceIndex++;
        } else {
            int ns = nextReadableWithText();
            if (ns < 0) {
                finishBook();
                return false;
            }
            loadSection(ns);
            sectionIndex = ns;
            sentenceIndex = 0;
        }
        announceAndSpeak();
        return true;
    }

    /** 从头重读当前句（切换音色/语速后立即生效用）；暂停态只重发高亮不发声。 */
    public boolean replayCurrent() {
        if (state == State.IDLE || book == null) return false;
        sink.stop();
        currentUtteranceId = "";
        announceAndSpeak();
        return true;
    }

    /** 上一句（节首回到上一可读节末句）；已在全书开头则重读当前句。 */
    public boolean prev() {
        if (state == State.IDLE || book == null) return false;
        sink.stop();
        currentUtteranceId = "";
        if (sentenceIndex > 0) {
            sentenceIndex--;
        } else {
            int ps = prevReadableWithText();
            if (ps >= 0) {
                loadSection(ps);
                sectionIndex = ps;
                sentenceIndex = Math.max(0, sentences.size() - 1);
            }
        }
        announceAndSpeak();
        return true;
    }

    // ---------- 引擎回调 ----------

    public void onUtteranceStart(String id) {
        // 句级高亮在 speak 前就发了，这里不需要做事
    }

    public void onUtteranceDone(String id) {
        if (state != State.PLAYING) return;
        if (id == null || !id.equals(currentUtteranceId)) return;
        currentUtteranceId = "";
        advanceAfterDone();
    }

    public void onWatchdogTimeout(String id) {
        if (state != State.PLAYING) return;
        if (id == null || !id.equals(currentUtteranceId)) return;
        currentUtteranceId = "";
        advanceAfterDone();
    }

    public void onUtteranceError(String id, String message) {
        if (state == State.IDLE) return;
        if (id != null && !id.equals(currentUtteranceId)) return;
        currentUtteranceId = "";
        sink.stop();
        state = State.IDLE;
        fireState();
        if (listener != null) listener.onError("朗读失败：" + (message == null ? "引擎错误" : message));
    }

    // ---------- 内部 ----------

    private SentenceSplitter.Sentence cur() {
        if (sentenceIndex < 0 || sentenceIndex >= sentences.size()) return null;
        return sentences.get(sentenceIndex);
    }

    private int sentenceContaining(int offset) {
        int idx = 0;
        for (int i = 0; i < sentences.size(); i++) {
            SentenceSplitter.Sentence s = sentences.get(i);
            if (s.end > offset) return i;
        }
        return Math.max(0, sentences.size() - 1);
    }

    private boolean loadSection(int si) {
        if (book == null || si < 0 || si >= book.sections.size()) {
            sentences = new ArrayList<>();
            return false;
        }
        sentences = SentenceSplitter.split(book.sections.get(si).flatText);
        return !sentences.isEmpty();
    }

    private int firstReadableWithText(int from, int dir) {
        int n = book.sections.size();
        int i = Math.max(0, Math.min(from, n - 1));
        int guard = n;
        while (i >= 0 && i < n && guard-- > 0) {
            int r = book.readableSection(i, dir);
            if (r < 0) return -1;
            if (!SentenceSplitter.split(book.sections.get(r).flatText).isEmpty()) return r;
            i = r + (dir < 0 ? -1 : 1);
        }
        return -1;
    }

    private int nextReadableWithText() {
        for (int i = sectionIndex + 1; i < book.sections.size(); i++) {
            if (!SentenceSplitter.split(book.sections.get(i).flatText).isEmpty()) return i;
        }
        return -1;
    }

    private int prevReadableWithText() {
        for (int i = sectionIndex - 1; i >= 0; i--) {
            if (!SentenceSplitter.split(book.sections.get(i).flatText).isEmpty()) return i;
        }
        return -1;
    }

    private void advanceAfterDone() {
        if (sentenceIndex + 1 < sentences.size()) {
            sentenceIndex++;
            announceAndSpeak();
            return;
        }
        int ns = nextReadableWithText();
        if (ns < 0) {
            finishBook();
            return;
        }
        loadSection(ns);
        sectionIndex = ns;
        sentenceIndex = 0;
        announceAndSpeak();
    }

    /** 预读句数：一次把后面两句交给 Sink 预合成，给慢模型（RTF>0.6）攒出缓冲。 */
    private static final int PREFETCH_AHEAD = 2;

    private void announceAndSpeak() {
        SentenceSplitter.Sentence s = cur();
        if (s == null) {
            finishBook();
            return;
        }
        currentUtteranceId = "t" + (++seq) + ":" + sectionIndex + ":" + s.start;
        if (listener != null) listener.onSentence(sectionIndex, s.start, s.end);
        if (state == State.PLAYING) {
            String text = book.sections.get(sectionIndex).flatText.substring(s.start, s.end);
            sink.speak(text, currentUtteranceId);
            for (String nt : upcomingTexts(PREFETCH_AHEAD)) sink.prefetch(nt);
        }
    }

    /** 当前句之后的至多 max 句文本（先同节后续句，不够再跨到后面可读节；没有返回空表）。 */
    private List<String> upcomingTexts(int max) {
        List<String> out = new ArrayList<>();
        if (book == null) return out;
        for (int i = sentenceIndex + 1; i < sentences.size() && out.size() < max; i++) {
            SentenceSplitter.Sentence ns = sentences.get(i);
            out.add(book.sections.get(sectionIndex).flatText.substring(ns.start, ns.end));
        }
        for (int si = sectionIndex + 1; si < book.sections.size() && out.size() < max; si++) {
            String flat = book.sections.get(si).flatText;
            List<SentenceSplitter.Sentence> list = SentenceSplitter.split(flat);
            if (list.isEmpty()) continue;
            for (int i = 0; i < list.size() && out.size() < max; i++) {
                SentenceSplitter.Sentence ns = list.get(i);
                out.add(flat.substring(ns.start, ns.end));
            }
        }
        return out;
    }

    private void finishBook() {
        sink.stop();
        currentUtteranceId = "";
        state = State.IDLE;
        fireState();
        if (listener != null) listener.onFinished();
    }

    private void fail(String msg) {
        state = State.IDLE;
        fireState();
        if (listener != null) listener.onError(msg);
    }

    private void fireState() {
        if (listener != null) listener.onState(state);
    }
}