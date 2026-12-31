package com.freereader.android.engine;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

import com.freereader.android.core.tts.TtsAudio;
import com.freereader.android.core.tts.TtsCatalog;
import com.freereader.android.core.tts.TtsTextNormalize;
import com.freereader.android.core.tts.TtsTuning;
import com.freereader.android.diag.Log;
import com.freereader.android.store.Prefs;
import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.GenerationConfig;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 内嵌 sherpa-onnx 朗读引擎（App 自带运行时，音色只是下载的模型数据文件）：
 *  - 引擎 = APK 里的 jniLibs/arm64-v8a（libonnxruntime.so + libsherpa-onnx-jni.so）+ AAR 的 Java 接口类；
 *  - 音色 = files/tts/models/<id>/ 下的模型文件（由 {@link TtsDownloads} 下载、校验），
 *    同一时刻可保留多个模型，切换 = 用另一个模型目录重新 new OfflineTts；
 *  - 逐句朗读：每句用 OfflineTts.generateWithConfig 合成 float[] 采样，再用 AudioTrack 流式播放（单声道）；
 *  - 并行安全：合成/播放在单线程 worker 上做，stop() 用 generation 计数让旧任务的回调/播放立刻作废；
 *  - 回调统一 post 到主线程（与旧的系统 TextToSpeech 封装同一套 Callback）。
 */
public final class TtsEngine {

    public interface Callback {
        void onReady(String engine, String voice, boolean offline);

        void onInitFailed(String message);

        void onUtteranceStart(String id);

        void onUtteranceDone(String id);

        void onUtteranceError(String id, String message);
    }

    private static final long INIT_TIMEOUT_MS = 60000;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Callback cb;
    private final String modelId;
    private final TtsTuning tuning;
    private final Object audioLock = new Object();
    private final ExecutorService synth = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tts-synth");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService play = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tts-play");
        t.setDaemon(true);
        return t;
    });

    private static final int CACHE_MAX = 4;

    /** 句首/句尾静音裁剪阈值（float 采样幅度）与保留的边距。 */
    private static final float SILENCE_THRESHOLD = 0.008f;
    private static final int SILENCE_PAD_MS = 20;

    private static final class CachedAudio {
        final float[] samples;
        final int sampleRate;

        CachedAudio(float[] samples, int sampleRate) {
            this.samples = samples;
            this.sampleRate = sampleRate;
        }
    }

    /** 已合成句子的小 LRU（按文本+语速+说话人区分），配合 {@link #prefetch} 消除句间合成停顿。 */
    private final java.util.LinkedHashMap<String, CachedAudio> cache =
            new java.util.LinkedHashMap<>(4, 0.75f, true);
    private final java.util.HashSet<String> prefetching = new java.util.HashSet<>();

    private volatile OfflineTts tts;
    private volatile boolean ready = false;
    private volatile boolean released = false;
    private volatile boolean initDone = false;
    private volatile float rate = 1.0f;
    private volatile int gen = 0;
    private volatile int speakerId = 0;
    private volatile boolean zhOnly = false;
    private AudioTrack track;
    private String modelName = "";
    private int sampleRate = 0;
    private int numSpeakers = 0;
    private Runnable initTimeout;

    /** @param modelId 要加载的音色模型 id（{@link TtsCatalog.Entry#id}） */
    public TtsEngine(Context c, Callback cb, String modelId) {
        this(c, cb, modelId, 0);
    }

    /** @param speakerId 多说话人模型用的说话人 id（越界在加载后按实际说话人数 clamp） */
    public TtsEngine(Context c, Callback cb, String modelId, int speakerId) {
        this(c, cb, modelId, speakerId, new Prefs(c).ttsTuning(modelId));
    }

    /** 试听可传未保存的参数；合成和预读共用本实例的配置与缓存。 */
    public TtsEngine(Context c, Callback cb, String modelId, int speakerId, TtsTuning tuning) {
        this.ctx = c.getApplicationContext();
        this.cb = cb;
        this.modelId = modelId == null ? "" : modelId.trim();
        this.speakerId = Math.max(0, speakerId);
        this.tuning = tuning;
        this.rate = tuning.rate;
    }

    public void init() {
        final TtsCatalog.Entry entry = TtsCatalog.find(modelId);
        Log.line("tts", "初始化内嵌引擎（sherpa-onnx " + TtsCatalog.VERSION + "） 音色="
                + (entry == null ? ("<无效 id=" + modelId + ">") : entry.id));
        initTimeout = () -> {
            if (initDone || released) return;
            initDone = true;
            Log.line("tts", "引擎初始化超时 " + INIT_TIMEOUT_MS + "ms");
            cb.onInitFailed("加载音色超时（" + (entry == null ? modelId : entry.name) + "）");
        };
        main.postDelayed(initTimeout, INIT_TIMEOUT_MS);
        synth.execute(() -> {
            try {
                if (entry == null) {
                    failInit("还没有启用的朗读音色：请到 设置 → 音色管理 下载并启用一个音色");
                    return;
                }
                if (!TtsDownloads.isComplete(ctx, entry)) {
                    failInit("音色「" + entry.name + "」的文件不完整，请到 设置 → 音色管理 重新下载");
                    return;
                }
                File dir = TtsDownloads.modelDir(ctx, entry.id);
                zhOnly = entry.zhOnly;
                OfflineTtsConfig config = buildConfig(entry, dir, tuning);
                OfflineTts loaded;
                try {
                    loaded = new OfflineTts((AssetManager) null, config);
                } catch (UnsatisfiedLinkError e) {
                    Log.line("tts", "内嵌原生库加载失败 " + Log.stack(e));
                    failInit("内嵌朗读引擎原生库加载失败（当前设备可能不是 arm64-v8a）");
                    return;
                } catch (Throwable t) {
                    Log.line("tts", "创建 OfflineTts 失败 " + Log.stack(t));
                    failInit("加载音色失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
                    return;
                }
                if (released || initDone) {
                    try {
                        loaded.release();
                    } catch (Throwable ignored) {
                    }
                    return;
                }
                tts = loaded;
                sampleRate = loaded.sampleRate();
                numSpeakers = loaded.numSpeakers();
                if (numSpeakers > 0) {
                    new Prefs(ctx).setTtsSpeakerCount(entry.id, numSpeakers);
                    if (speakerId >= numSpeakers) {
                        Log.line("tts", "说话人 id 越界回退：" + speakerId + " / " + numSpeakers);
                        speakerId = Math.max(0, numSpeakers - 1);
                    }
                }
                modelName = entry.name;
                ready = true;
                initDone = true;
                main.post(() -> {
                    if (released) return;
                    main.removeCallbacks(initTimeout);
                    Log.line("tts", "内嵌引擎就绪 音色=" + entry.id + " 名称=" + entry.name
                            + " 采样率=" + sampleRate + " 说话人数=" + numSpeakers + " rate=" + rate);
                    cb.onReady("sherpa-onnx " + TtsCatalog.VERSION, entry.name, true);
                });
            } catch (Throwable t) {
                Log.line("tts", "引擎初始化异常 " + Log.stack(t));
                failInit("加载音色失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
            }
        });
    }

    private void failInit(String message) {
        if (released || initDone) return;
        initDone = true;
        main.post(() -> {
            if (released) return;
            main.removeCallbacks(initTimeout);
            cb.onInitFailed(message);
        });
    }

    private static OfflineTtsConfig buildConfig(TtsCatalog.Entry e, File dir, TtsTuning tuning) {
        String base = dir.getAbsolutePath();
        OfflineTtsModelConfig mc = new OfflineTtsModelConfig();
        if ("matcha".equals(e.kind)) {
            OfflineTtsMatchaModelConfig m = new OfflineTtsMatchaModelConfig();
            m.setAcousticModel(abs(base, e.modelFile));
            m.setVocoder(abs(base, e.vocoderFile));
            m.setLexicon(abs(base, e.lexiconFile));
            m.setTokens(abs(base, e.tokensFile));
            m.setNoiseScale(1.0f);
            m.setLengthScale(1.0f);
            mc.setMatcha(m);
        } else {
            OfflineTtsVitsModelConfig v = new OfflineTtsVitsModelConfig();
            v.setModel(abs(base, e.modelFile));
            v.setLexicon(abs(base, e.lexiconFile));
            v.setTokens(abs(base, e.tokensFile));
            v.setNoiseScale(tuning.noiseScale);
            v.setNoiseScaleW(tuning.noiseScaleW);
            v.setLengthScale(1.0f);
            mc.setVits(v);
        }
        mc.setNumThreads(numThreads());
        mc.setDebug(false);
        mc.setProvider("cpu");
        OfflineTtsConfig c = new OfflineTtsConfig();
        c.setModel(mc);
        c.setRuleFsts(joinAbs(base, e.ruleFsts));
        c.setRuleFars(joinAbs(base, e.ruleFars));
        c.setMaxNumSentences(1);
        c.setSilenceScale(tuning.silenceScale);
        return c;
    }

    /**
     * 合成线程数：实测（V2361A，7 核）2 线程时 zh-hf-fanchen-C RTF≈0.84、melo RTF≈1.12（比实时慢，句间必停顿），
     * 4 线程降到 0.47 / 0.65。取 min(4, max(2, 核数-1))。
     */
    private static int numThreads() {
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(2, Math.min(4, cores - 1));
    }

    /**
     * 合成前文本规范化：全角数字/字母转半角、+=加；纯中文模型再把拉丁字母换成中文字母读音；
     * 最后删掉紧挨汉字的空格（前端会把空格当空格 token 念出声，章节标题「第5章 山边小村」尤其明显）。
     */
    private String prepareText(String text) {
        return TtsTextNormalize.prepare(text, zhOnly);
    }

    private static String abs(String base, String rel) {
        if (rel == null || rel.isEmpty()) return "";
        if (rel.startsWith("/")) return rel;
        return base + "/" + rel;
    }

    private static String joinAbs(String base, String csv) {
        if (csv == null || csv.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String part : csv.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(",");
            sb.append(abs(base, p));
        }
        return sb.toString();
    }

    public boolean isReady() {
        return ready && !released;
    }

    public void setRate(float r) {
        float v = Math.max(0.5f, Math.min(2.5f, r));
        if (v != rate) {
            rate = v;
            cacheClear();
        }
    }

    public float rate() {
        return rate;
    }

    public int sampleRate() {
        return sampleRate;
    }

    public int numSpeakers() {
        return numSpeakers;
    }

    public String modelName() {
        return modelName;
    }

    /** 切换说话人（多说话人模型；下一次合成生效，越界自动 clamp）。 */
    public void setSpeakerId(int sid) {
        int v = Math.max(0, sid);
        if (numSpeakers > 0) v = Math.min(v, numSpeakers - 1);
        if (v != speakerId) cacheClear();
        speakerId = v;
        Log.line("tts", "切换说话人 → " + speakerId + " / " + numSpeakers);
    }

    public int speakerId() {
        return speakerId;
    }

    /**
     * 读取某模型目录的说话人数量（不常驻：临时加载模型读 numSpeakers 后立刻释放）。
     * 只能在工作线程调用；失败返回 -1。
     */
    public static int probeSpeakerCount(Context c, String modelId) {
        TtsCatalog.Entry e = TtsCatalog.find(modelId);
        if (e == null || !TtsDownloads.isComplete(c, e)) return -1;
        OfflineTts tts = null;
        try {
            OfflineTtsConfig config = buildConfig(e, TtsDownloads.modelDir(c, e.id), TtsTuning.DEFAULT);
            tts = new OfflineTts((AssetManager) null, config);
            int n = tts.numSpeakers();
            if (n > 0) new Prefs(c).setTtsSpeakerCount(e.id, n);
            Log.line("tts", "读取说话人数量 id=" + e.id + " → " + n);
            return n;
        } catch (Throwable t) {
            Log.line("tts", "读取说话人数量失败 id=" + modelId + " " + Log.stack(t));
            return -1;
        } finally {
            if (tts != null) {
                try {
                    tts.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 朗读一句（异步：合成 worker 合成 float[] → 播放 worker AudioTrack 播放 → 回调 onUtteranceDone）。 */
    public void speak(String text, String utteranceId) {
        if (!ready || released || tts == null) {
            main.post(() -> {
                if (!released) cb.onUtteranceError(utteranceId, "语音引擎未就绪");
            });
            return;
        }
        final int myGen = ++gen;
        final float speed = rate;
        final int sid = speakerNow();
        final String textSafe = prepareText(text);
        final String key = cacheKey(textSafe, speed, sid);
        CachedAudio hit = cacheGet(key);
        if (hit != null) {
            enqueuePlay(hit, textSafe, utteranceId, myGen, 0L);
            return;
        }
        final OfflineTts engine = tts;
        synth.execute(() -> {
            if (released || myGen != gen) return;
            CachedAudio audio = cacheGet(key);
            long synthMs = 0;
            if (audio == null) {
                long t0 = System.currentTimeMillis();
                try {
                    audio = synthOne(engine, textSafe, sid, speed);
                } catch (Throwable t) {
                    if (released || myGen != gen) return;
                    Log.line("tts", "合成失败 id=" + utteranceId + " " + Log.stack(t));
                    final String msg = "合成失败：" + (t.getMessage() == null ? t.toString() : t.getMessage());
                    main.post(() -> {
                        if (!released && myGen == gen) cb.onUtteranceError(utteranceId, msg);
                    });
                    return;
                }
                synthMs = System.currentTimeMillis() - t0;
                if (audio == null) {
                    main.post(() -> {
                        if (!released && myGen == gen) cb.onUtteranceError(utteranceId, "合成结果为空");
                    });
                    return;
                }
                cachePut(key, audio);
            }
            if (released || myGen != gen) return;
            enqueuePlay(audio, textSafe, utteranceId, myGen, synthMs);
        });
    }

    /** 预合成一句（不播放、不回调）；放在后台合成线程上，和当前句播放并行，下一句 speak 命中缓存直接播。 */
    public void prefetch(String text) {
        if (!ready || released || tts == null) return;
        final String textSafe = prepareText(text);
        if (textSafe.isEmpty()) return;
        final float speed = rate;
        final int sid = speakerNow();
        final String key = cacheKey(textSafe, speed, sid);
        synchronized (cache) {
            if (cache.containsKey(key) || prefetching.contains(key)) return;
            prefetching.add(key);
        }
        final OfflineTts engine = tts;
        try {
            synth.execute(() -> {
                try {
                    if (released || cacheGet(key) != null) return;
                    long t0 = System.currentTimeMillis();
                    CachedAudio a = synthOne(engine, textSafe, sid, speed);
                    if (a != null && !released) {
                        cachePut(key, a);
                        Log.line("tts", "预合成完成 字数=" + textSafe.length() + " 采样=" + a.samples.length
                                + " 耗时=" + (System.currentTimeMillis() - t0) + "ms");
                    }
                } catch (Throwable t) {
                    Log.line("tts", "预合成失败 " + (t.getMessage() == null ? t.toString() : t.getMessage()));
                } finally {
                    synchronized (cache) {
                        prefetching.remove(key);
                    }
                }
            });
        } catch (Throwable ignored) {
            synchronized (cache) {
                prefetching.remove(key);
            }
        }
    }

    private void enqueuePlay(final CachedAudio audio, final String text, final String utteranceId,
                             final int myGen, final long synthMs) {
        try {
            play.execute(() -> {
                if (released || myGen != gen) return;
                main.post(() -> {
                    if (!released && myGen == gen) cb.onUtteranceStart(utteranceId);
                });
                try {
                    playSamples(audio.samples, audio.sampleRate, myGen);
                } catch (Throwable t) {
                    if (released || myGen != gen) return;
                    Log.line("tts", "播放失败 id=" + utteranceId + " " + Log.stack(t));
                    final String msg = "播放失败：" + (t.getMessage() == null ? t.toString() : t.getMessage());
                    main.post(() -> {
                        if (!released && myGen == gen) cb.onUtteranceError(utteranceId, msg);
                    });
                    return;
                }
                if (released || myGen != gen) return;
                Log.line("tts", "句完成 id=" + utteranceId + " 字数=" + text.length()
                        + " 采样=" + audio.samples.length + " 合成=" + synthMs + "ms");
                main.post(() -> {
                    if (!released && myGen == gen) cb.onUtteranceDone(utteranceId);
                });
            });
        } catch (Throwable ignored) {
        }
    }

    private CachedAudio synthOne(OfflineTts engine, String text, int sid, float speed) {
        // 单句生成也显式传入停顿倍率，试听、正文和预读走同一条路径。
        GenerationConfig config = new GenerationConfig();
        config.setSid(sid);
        config.setSpeed(speed);
        config.setSilenceScale(tuning.silenceScale);
        GeneratedAudio audio = engine.generateWithConfig(text, config);
        if (audio == null) return null;
        float[] samples = audio.getSamples();
        int sr = audio.getSampleRate();
        if (samples == null || samples.length == 0 || sr <= 0) return null;
        float[] trimmed = trimSilence(samples, sr);
        return new CachedAudio(trimmed, sr);
    }

    /**
     * 裁掉合成音频首尾的静音（实测各模型句首 ~50–115 ms、句尾 ~40–160 ms 的静音），
     * 每边保留 {@link #SILENCE_PAD_MS} 毫秒避免截断起音/尾音。全静音时原样返回。
     */
    static float[] trimSilence(float[] s, int sr) {
        int first = -1;
        int last = -1;
        for (int i = 0; i < s.length; i++) {
            if (Math.abs(s[i]) >= SILENCE_THRESHOLD) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (first < 0) return s;
        int pad = Math.max(1, sr * SILENCE_PAD_MS / 1000);
        int from = Math.max(0, first - pad);
        int to = Math.min(s.length, last + 1 + pad);
        if (from == 0 && to == s.length) return s;
        float[] out = new float[to - from];
        System.arraycopy(s, from, out, 0, out.length);
        return out;
    }

    private static String cacheKey(String text, float speed, int sid) {
        return sid + "|" + speed + "|" + text;
    }

    private int speakerNow() {
        return Math.max(0, Math.min(speakerId, Math.max(0, numSpeakers - 1)));
    }

    private CachedAudio cacheGet(String key) {
        synchronized (cache) {
            return cache.get(key);
        }
    }

    private void cachePut(String key, CachedAudio audio) {
        synchronized (cache) {
            cache.put(key, audio);
            while (cache.size() > CACHE_MAX) {
                java.util.Iterator<String> it = cache.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
        }
    }

    private void cacheClear() {
        synchronized (cache) {
            cache.clear();
            prefetching.clear();
        }
    }

    /**
     * 在 worker 线程上把 float 采样（[-1,1]，单声道）流式写进 AudioTrack 并等播完。
     *
     * 两个真机踩过的硬要求（vivo V2361A 实测）：
     *  1) 先写满一个缓冲区再 play()，短句（短于一个缓冲区的采样）末尾补静音凑满 ——
     *     缓冲区没填满时 AudioFlinger 不出声，短句完全没声音且播放头一直是 0；
     *  2) 等播完时播放头不动不能死等：写完后最多再等「一个缓冲区时长 + 600ms」就收尾并记日志
     *     （旧代码固定等「整句时长 + 3s」，短句会白卡 3.2s）。
     */
    private void playSamples(float[] samples, int sr, int myGen) throws Exception {
        int minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT);
        int bufFrames = TtsAudio.bufferFrames(sr, minBuf);
        float[] data = TtsAudio.padToBuffer(samples, bufFrames);
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                .setBufferSizeInBytes(bufFrames * TtsAudio.BYTES_PER_FRAME)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        synchronized (audioLock) {
            if (released || myGen != gen) {
                t.release();
                return;
            }
            track = t;
        }
        try {
            int chunk = Math.max(256, bufFrames / 2);
            int preload = Math.min(data.length, bufFrames);
            int offset = 0;
            while (offset < preload) {
                if (released || myGen != gen) return;
                int n = Math.min(chunk, preload - offset);
                int w = t.write(data, offset, n, AudioTrack.WRITE_BLOCKING);
                if (w < 0) throw new Exception("AudioTrack.write 返回 " + w);
                offset += w;
            }
            t.play();
            while (offset < data.length) {
                if (released || myGen != gen) return;
                int n = Math.min(chunk, data.length - offset);
                int w = t.write(data, offset, n, AudioTrack.WRITE_BLOCKING);
                if (w < 0) throw new Exception("AudioTrack.write 返回 " + w);
                offset += w;
            }
            // 等缓冲里剩下的声音播完（否则 stop 会掐掉尾巴）：写完后最多还剩一个缓冲区在播
            long tailMs = (long) bufFrames * 1000L / sr + 600L;
            long deadline = System.currentTimeMillis() + tailMs;
            while (System.currentTimeMillis() < deadline) {
                if (released || myGen != gen) return;
                if (t.getPlaybackHeadPosition() >= data.length) break;
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            int head = t.getPlaybackHeadPosition();
            if (head < data.length) {
                Log.line("tts", "播放头未到预期 head=" + head + " total=" + data.length
                        + " 采样率=" + sr + "（等 " + tailMs + "ms 后收尾）");
            }
        } finally {
            synchronized (audioLock) {
                if (track == t) track = null;
            }
            try {
                t.pause();
                t.flush();
                t.stop();
            } catch (Throwable ignored) {
            }
            t.release();
        }
    }

    public void stop() {
        gen++;
        AudioTrack t;
        synchronized (audioLock) {
            t = track;
        }
        if (t != null) {
            try {
                t.pause();
                t.flush();
                t.stop();
            } catch (Throwable ignored) {
            }
        }
    }

    public void release() {
        if (released) return;
        released = true;
        ready = false;
        main.removeCallbacks(initTimeout);
        stop();
        // 在合成 worker 上释放：单线程排队保证不跟正在跑的 generate 抢 native 指针
        try {
            synth.execute(() -> {
                final OfflineTts toFree = tts;
                tts = null;
                if (toFree != null) {
                    try {
                        toFree.release();
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
        try {
            synth.shutdown();
        } catch (Throwable ignored) {
        }
        cacheClear();
        try {
            play.shutdownNow();
        } catch (Throwable ignored) {
        }
        Log.line("tts", "内嵌引擎释放");
    }

    /** 已下载音色的简称列表（诊断用）。 */
    public static List<String> describeModels(Context c) {
        List<String> out = new ArrayList<>();
        for (TtsCatalog.Entry e : TtsCatalog.all()) {
            if (TtsDownloads.isComplete(c, e)) out.add(e.id);
        }
        return out;
    }
}
