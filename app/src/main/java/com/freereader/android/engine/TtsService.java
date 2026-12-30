package com.freereader.android.engine;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.tts.TtsCatalog;
import com.freereader.android.core.tts.TtsController;
import com.freereader.android.core.tts.VoiceCatalog;
import com.freereader.android.diag.Log;
import com.freereader.android.store.LibraryStore;
import com.freereader.android.store.Prefs;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 朗读前台服务（mediaPlayback）：持有系统 TTS 引擎 + 纯 Java 朗读状态机，
 * 负责锁屏/后台继续、通知/锁屏控制（MediaStyle + MediaSession）、音频焦点、进度落盘。
 *
 * 生命周期：Activity 调 {@link #startReading} → onStartCommand → 初始化 TTS → 开始朗读；
 * 用户选「停止」/ 引擎错误 / 全书读完 → 释放引擎、stopForeground、stopSelf。
 * 手动翻页/目录跳转不经过这里，朗读进度与位置完全由服务里的控制器决定（拍板：朗读进度不受翻页影响）。
 */
public final class TtsService extends Service {

    public interface Listener {
        void onTtsState(TtsController.State state);

        void onTtsSentence(int sectionIndex, int start, int end);

        void onTtsFinished();

        void onTtsError(String message);
    }

    /** 供阅读页读取的当前朗读状态（手动翻页不影响它）。 */
    public static final class Snapshot {
        public String bookId = "";
        public String bookTitle = "";
        public int sectionIndex = -1;
        public int sentenceStart = 0;
        public int sentenceEnd = 0;
        public TtsController.State state = TtsController.State.IDLE;
    }

    private static final String TAG = "tts";
    private static final String CHANNEL_ID = "tts";
    private static final int NOTIF_ID = 1001;
    private static final int REQ_CONTENT = 101;
    private static final int REQ_PREV = 102;
    private static final int REQ_TOGGLE = 103;
    private static final int REQ_NEXT = 104;
    private static final int REQ_STOP = 105;

    public static final String ACTION_START = "com.freereader.android.tts.action.START";
    public static final String ACTION_TOGGLE = "com.freereader.android.tts.action.TOGGLE";
    public static final String ACTION_PREV = "com.freereader.android.tts.action.PREV";
    public static final String ACTION_NEXT = "com.freereader.android.tts.action.NEXT";
    public static final String ACTION_STOP = "com.freereader.android.tts.action.STOP";

    private static final class StartReq {
        String bookId;
        String bookTitle;
        Book book;
        int sectionIndex;
        int offset;
        float rate;
    }

    private static StartReq pending;
    private static TtsService inst;
    private static final List<Listener> listeners = new ArrayList<>();

    // ---------- 静态入口（全部主线程） ----------

    public static void startReading(Context c, String bookId, String bookTitle, Book book,
                                    int sectionIndex, int offset, float rate) {
        StartReq r = new StartReq();
        r.bookId = bookId == null ? "" : bookId;
        r.bookTitle = bookTitle == null ? "" : bookTitle;
        r.book = book;
        r.sectionIndex = sectionIndex;
        r.offset = offset;
        r.rate = rate;
        pending = r;
        Intent i = new Intent(c, TtsService.class).setAction(ACTION_START);
        c.startForegroundService(i);
    }

    public static TtsService get() {
        return inst;
    }

    public static void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public static void removeListener(Listener l) {
        listeners.remove(l);
    }

    public static boolean isActiveFor(String bookId) {
        TtsService s = inst;
        return s != null && bookId != null && bookId.equals(s.bookId) && s.controller != null
                && s.controller.state() != TtsController.State.IDLE;
    }

    public static Snapshot snapshot() {
        TtsService s = inst;
        if (s == null || s.controller == null) return null;
        Snapshot sn = new Snapshot();
        sn.bookId = s.bookId;
        sn.bookTitle = s.bookTitle;
        sn.sectionIndex = s.controller.sectionIndex();
        sn.sentenceStart = s.controller.sentenceStart();
        sn.sentenceEnd = s.controller.sentenceEnd();
        sn.state = s.controller.state();
        return sn;
    }

    /** 通知/锁屏按钮走这里（服务已在前台，仍用 startForegroundService 兼容后台点击）。 */
    private static void sendCommand(Context c, String action) {
        if (inst == null) return;
        Intent i = new Intent(c, TtsService.class).setAction(action);
        c.startForegroundService(i);
    }

    /** 供界面直接调用（主线程）。 */
    public static void togglePlay(Context c) {
        sendCommand(c, ACTION_TOGGLE);
    }

    public static void prevSentence(Context c) {
        sendCommand(c, ACTION_PREV);
    }

    public static void nextSentence(Context c) {
        sendCommand(c, ACTION_NEXT);
    }

    public static void stopReading(Context c) {
        TtsService s = inst;
        if (s != null) {
            s.stopAll();
        } else {
            sendCommand(c, ACTION_STOP);
        }
    }

    /** 当前生效的音色模型 id（偏好模型已下载就用它，否则取目录里第一个已下载的；都没有返回空串）。 */
    public static String resolveActiveModel(Context c) {
        Prefs p = new Prefs(c);
        return VoiceCatalog.effectiveModel(p.ttsModelId(), TtsDownloads.downloadedIds(c));
    }

    /** 当前生效音色的展示名（未下载任何音色时给提示文案）。 */
    public static String modelLabel(Context c) {
        String id = resolveActiveModel(c);
        TtsCatalog.Entry e = TtsCatalog.find(id);
        return e == null ? "未下载音色" : e.name;
    }

    /** 切换朗读音色模型：写 Prefs；正在朗读/暂停时用新模型从当前句重开（暂停态保持暂停）。 */
    public static boolean setModelPreference(Context c, String modelId) {
        String want = modelId == null ? "" : modelId.trim();
        TtsService s = inst;
        if (s == null) {
            new Prefs(c.getApplicationContext()).setTtsModelId(want);
            return true;
        }
        return s.applyModel(want);
    }

    /** 当前生效模型的说话人 id（多说话人模型用；单说话人恒为 0）。 */
    public static int speaker(Context c) {
        TtsService s = inst;
        if (s != null && s.engine != null && s.engine.isReady()) return s.engine.speakerId();
        String id = resolveActiveModel(c);
        return new Prefs(c).ttsSpeaker(id);
    }

    /** 当前生效模型的说话人数量（读缓存/引擎；未知返回 0，可用 {@link TtsEngine#probeSpeakerCount} 探测）。 */
    public static int speakerCount(Context c) {
        TtsService s = inst;
        if (s != null && s.engine != null && s.engine.isReady() && s.engine.numSpeakers() > 0) {
            return s.engine.numSpeakers();
        }
        String id = resolveActiveModel(c);
        return new Prefs(c).ttsSpeakerCount(id);
    }

    /** 切换当前模型的说话人：写 Prefs；正在朗读/暂停时立即从当前句重读（暂停态只换说话人）。 */
    public static void setSpeakerPreference(Context c, int sid) {
        int want = Math.max(0, sid);
        Prefs p = new Prefs(c.getApplicationContext());
        String id = resolveActiveModel(c);
        if (!id.isEmpty()) p.setTtsSpeaker(id, want);
        TtsService s = inst;
        if (s != null) s.applySpeaker(want);
    }

    /** 暂停朗读（返回书架等场景）：保留播放位置与通知，用户点「继续」可从当前句接着读。 */
    public static void pauseReading(Context c) {
        TtsService s = inst;
        if (s != null) s.doPause();
    }

    // ---------- 实例状态 ----------

    private final Handler main = new Handler(Looper.getMainLooper());
    private TtsEngine engine;
    private TtsController controller;
    private String bookId = "";
    private String bookTitle = "";
    private String engineName = "";
    private String voiceName = "";
    private float rate = 1.0f;
    private boolean starting = false;
    private boolean startPaused = false;
    private boolean restarting = false;
    private boolean closing = false;
    private boolean foreground = false;
    private Book startBook;
    private int startSection;
    private int startOffset;

    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean focusHeld = false;
    private boolean pausedByFocus = false;

    private MediaSession session;
    private NotificationManager nm;

    private ExecutorService io;
    private LibraryStore store;
    private long lastProgressSave = 0;

    private Runnable watchdog;
    private String watchdogId = "";

    // ---------- 生命周期 ----------

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        io = Executors.newSingleThreadExecutor();
        store = new LibraryStore(this);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        createChannel();
        try {
            session = new MediaSession(this, "FreeReaderTTS");
            session.setPlaybackToLocal(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            session.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    doToggleOrResume();
                }

                @Override
                public void onPause() {
                    doPause();
                }

                @Override
                public void onStop() {
                    stopAll();
                }

                @Override
                public void onSkipToNext() {
                    doNext();
                }

                @Override
                public void onSkipToPrevious() {
                    doPrev();
                }
            }, main);
            session.setActive(true);
        } catch (Throwable t) {
            Log.line(TAG, "MediaSession 创建失败 " + Log.stack(t));
        }
        Log.line(TAG, "服务创建");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_START.equals(action)) {
            if (closing) {
                Log.line(TAG, "服务正在收尾，忽略本次启动");
                ensureForeground();
                stopForegroundCompat();
                stopSelf();
                return START_NOT_STICKY;
            }
            StartReq r = pending;
            pending = null;
            if (r == null || r.book == null) {
                Log.line(TAG, "缺少启动参数，退出");
                ensureForeground();
                stopForegroundCompat();
                stopSelf();
                return START_NOT_STICKY;
            }
            begin(r);
            return START_NOT_STICKY;
        }
        // 通知/锁屏按钮命令：先保证在前台（Android 14 要求 startForegroundService 后 5 秒内 startForeground）
        if (controller == null && engine == null) {
            Log.line(TAG, "无朗读会话，忽略命令 " + action);
            stopSelf();
            return START_NOT_STICKY;
        }
        ensureForeground();
        if (ACTION_STOP.equals(action)) {
            stopAll();
        } else if (ACTION_TOGGLE.equals(action)) {
            doToggleOrResume();
        } else if (ACTION_PREV.equals(action)) {
            doPrev();
        } else if (ACTION_NEXT.equals(action)) {
            doNext();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        Log.line(TAG, "服务销毁");
        hardClose();
        if (session != null) {
            try {
                session.setActive(false);
                session.release();
            } catch (Throwable ignored) {
            }
            session = null;
        }
        if (inst == this) inst = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------- 启动/关闭 ----------

    private void begin(StartReq r) {
        if (closing) return;
        ensureForeground();
        // 已有朗读在跑（例如从另一本书/另一页重新开始）：先收掉旧引擎，不关服务
        if (engine != null || controller != null) {
            Log.line(TAG, "重新开始，释放旧引擎");
            saveProgressNow();
            disarmWatchdog();
            if (engine != null) {
                engine.release();
                engine = null;
            }
            if (controller != null) {
                closing = true; // 旧会话的 stop 不要触发 delayed cleanup
                controller.stop();
                closing = false;
                controller = null;
            }
            pausedByFocus = false;
        }
        bookId = r.bookId;
        bookTitle = r.bookTitle;
        rate = Math.max(TtsController.MIN_RATE, Math.min(TtsController.MAX_RATE, r.rate));
        startBook = r.book;
        startSection = r.sectionIndex;
        startOffset = r.offset;
        starting = true;
        startPaused = false;
        focusHeld = false;
        lastProgressSave = 0;
        acquireFocus();

        controller = new TtsController(sink);
        controller.setListener(ctrlListener);
        controller.setRate(rate);
        String modelId = resolveActiveModel(this);
        if (!modelId.isEmpty() && !modelId.equals(new Prefs(this).ttsModelId())) {
            new Prefs(this).setTtsModelId(modelId);
        }
        engine = new TtsEngine(this, engineCallback, modelId, new Prefs(this).ttsSpeaker(modelId));
        Log.line(TAG, "开始 书=《" + bookTitle + "》 sec=" + startSection + " off=" + startOffset
                + " rate=" + rate + " 音色=" + (modelId.isEmpty() ? "（未下载任何音色）" : modelId)
                + " 说话人=" + new Prefs(this).ttsSpeaker(modelId));
        updateSession(TtsController.State.PLAYING);
        updateNotification();
        engine.init();
    }

    private void hardClose() {
        if (closing) return;
        closing = true;
        disarmWatchdog();
        main.removeCallbacksAndMessages(null);
        saveProgressNowNow();
        releaseFocus();
        if (engine != null) {
            engine.release();
            engine = null;
        }
        if (controller != null) {
            controller.stop();
            controller = null;
        }
        startBook = null;
        stopForegroundCompat();
        shutdownIo();
        notifyStateIdleSafe();
    }

    /** 用户停止 / 全书读完 / 引擎出错后的统一收尾。 */
    private void stopAll() {
        if (closing) return;
        Log.line(TAG, "停止朗读");
        saveProgressNowNow();
        TtsController c = controller;
        if (c != null && c.state() != TtsController.State.IDLE) {
            closing = true; // 先置位：controller.stop() 触发的 onState 不再调度收尾
            c.stop();
            closing = false;
        }
        hardClose();
        stopSelf();
    }

    private void scheduleIdleCleanup() {
        main.postDelayed(() -> {
            if (closing || starting || engine == null) return;
            if (controller == null || controller.state() == TtsController.State.IDLE) {
                Log.line(TAG, "朗读结束，收尾");
                hardClose();
                stopSelf();
            }
        }, 200);
    }

    // ---------- 控制 ----------

    private void doToggleOrResume() {
        if (controller == null) return;
        if (controller.state() == TtsController.State.PLAYING) {
            doPause();
        } else if (controller.state() == TtsController.State.PAUSED) {
            if (!focusHeld) acquireFocus();
            controller.resume();
        }
        updateNotification();
    }

    private void doPause() {
        if (controller == null) return;
        if (controller.state() == TtsController.State.PLAYING) controller.pause();
        updateNotification();
    }

    private void doNext() {
        if (controller == null) return;
        controller.next();
        updateNotification();
    }

    private void doPrev() {
        if (controller == null) return;
        controller.prev();
        updateNotification();
    }

    public void setRate(float r) {
        rate = Math.max(TtsController.MIN_RATE, Math.min(TtsController.MAX_RATE, r));
        if (controller != null) controller.setRate(rate);
        if (engine != null) engine.setRate(rate);
        Log.line(TAG, "语速 " + rate);
    }

    private boolean applyModel(String modelId) {
        String want = modelId == null ? "" : modelId.trim();
        new Prefs(this).setTtsModelId(want);
        Log.line(TAG, "音色模型偏好 → " + (want.isEmpty() ? "自动" : want));
        TtsController c = controller;
        Book b = c == null ? null : c.book();
        if (b == null || c.state() == TtsController.State.IDLE || engine == null) {
            // 当前没有在朗读：只记偏好，下次启动生效
            return true;
        }
        // 正在朗读/暂停：用新模型从当前句重开
        int sec = c.sectionIndex();
        int off = c.sentenceStart();
        boolean wasPaused = c.state() == TtsController.State.PAUSED;
        disarmWatchdog();
        restarting = true;
        if (engine != null) {
            engine.release();
            engine = null;
        }
        c.stop(); // 旧控制器的 IDLE 事件在 restarting 期间不通知 UI
        restarting = false;
        starting = true;
        startPaused = wasPaused;
        startBook = b;
        startSection = sec;
        startOffset = off;
        engine = new TtsEngine(this, engineCallback, want, new Prefs(this).ttsSpeaker(want));
        engine.setRate(rate);
        Log.line(TAG, "切换朗读音色模型，从当前句重开 sec=" + sec + " off=" + off + " paused=" + wasPaused);
        updateNotification();
        engine.init();
        return true;
    }

    private void applySpeaker(int sid) {
        if (engine == null) return;
        engine.setSpeakerId(sid);
        if (controller != null && controller.state() != TtsController.State.IDLE) {
            controller.replayCurrent();
        }
        updateNotification();
    }

    // ---------- 引擎回调（主线程） ----------

    private final TtsEngine.Callback engineCallback = new TtsEngine.Callback() {
        @Override
        public void onReady(String enginePkg, String voice, boolean offline) {
            if (closing || controller == null || startBook == null) return;
            starting = false;
            engineName = enginePkg;
            voiceName = voice;
            Log.line(TAG, "引擎就绪，" + (startPaused ? "定位到当前句（保持暂停）" : "开始朗读"));
            if (startPaused) {
                startPaused = false;
                controller.startPaused(startBook, startSection, startOffset);
            } else {
                controller.start(startBook, startSection, startOffset);
            }
            updateNotification();
        }

        @Override
        public void onInitFailed(String message) {
            if (closing) return;
            starting = false;
            Log.line(TAG, "引擎失败：" + message);
            notifyError(message);
            main.post(() -> {
                if (!closing) {
                    hardClose();
                    stopSelf();
                }
            });
        }

        @Override
        public void onUtteranceStart(String id) {
            // 句级高亮在 speak 前已发（见 TtsController.announceAndSpeak）
        }

        @Override
        public void onUtteranceDone(String id) {
            disarmWatchdog();
            if (controller != null) controller.onUtteranceDone(id);
        }

        @Override
        public void onUtteranceError(String id, String message) {
            disarmWatchdog();
            Log.line(TAG, "引擎错误 id=" + id + " " + message);
            if (controller != null) controller.onUtteranceError(id, message);
        }
    };

    // ---------- 控制器回调（主线程） ----------

    private final TtsController.Listener ctrlListener = new TtsController.Listener() {
        @Override
        public void onState(TtsController.State state) {
            if (restarting && state == TtsController.State.IDLE) return;
            Log.line(TAG, "状态 " + state);
            updateSession(state);
            updateNotification();
            for (Listener l : new ArrayList<>(listeners)) l.onTtsState(state);
            if (state == TtsController.State.IDLE && !closing) scheduleIdleCleanup();
        }

        @Override
        public void onSentence(int sectionIndex, int start, int end) {
            for (Listener l : new ArrayList<>(listeners)) l.onTtsSentence(sectionIndex, start, end);
            updateNotification();
            maybeSaveProgress();
        }

        @Override
        public void onFinished() {
            Log.line(TAG, "全书朗读完毕");
            for (Listener l : new ArrayList<>(listeners)) l.onTtsFinished();
        }

        @Override
        public void onError(String message) {
            Log.line(TAG, "控制器错误：" + message);
            for (Listener l : new ArrayList<>(listeners)) l.onTtsError(message);
        }
    };

    private final TtsController.Sink sink = new TtsController.Sink() {
        @Override
        public void speak(String text, String utteranceId) {
            if (engine == null) return;
            engine.speak(text, utteranceId);
            armWatchdog(utteranceId, text.length());
        }

        @Override
        public void stop() {
            disarmWatchdog();
            if (engine != null) engine.stop();
        }

        @Override
        public void prefetch(String text) {
            if (engine != null) engine.prefetch(text);
        }
    };

    // ---------- 看门狗（个别厂商引擎不回调 onDone） ----------

    private void armWatchdog(String id, int chars) {
        disarmWatchdog();
        long perChar = 260L;
        long expected = (long) (chars * perChar / Math.max(0.5f, controller == null ? 1f : controller.rate()));
        long timeout = Math.max(8000L, Math.min(120000L, expected * 2 + 4000L));
        watchdogId = id;
        watchdog = () -> {
            String wid = watchdogId;
            Log.line(TAG, "看门狗超时 id=" + wid + " chars=" + chars + " timeoutMs=" + timeout);
            watchdog = null;
            watchdogId = "";
            if (controller != null) controller.onWatchdogTimeout(wid);
        };
        main.postDelayed(watchdog, timeout);
    }

    private void disarmWatchdog() {
        if (watchdog != null) main.removeCallbacks(watchdog);
        watchdog = null;
        watchdogId = "";
    }

    // ---------- 音频焦点 ----------

    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> main.post(() -> {
        Log.line(TAG, "音频焦点变化 " + change);
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (pausedByFocus && controller != null && controller.state() == TtsController.State.PAUSED) {
                pausedByFocus = false;
                controller.resume();
            }
        } else if (change == AudioManager.AUDIOFOCUS_LOSS) {
            focusHeld = false;
            pausedByFocus = false;
            if (controller != null && controller.state() == TtsController.State.PLAYING) controller.pause();
            updateNotification();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (controller != null && controller.state() == TtsController.State.PLAYING) {
                controller.pause();
                pausedByFocus = true;
                updateNotification();
            }
        }
    });

    private void acquireFocus() {
        if (audioManager == null) return;
        try {
            if (focusRequest == null) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(focusListener, main)
                        .setWillPauseWhenDucked(true)
                        .build();
            }
            int r = audioManager.requestAudioFocus(focusRequest);
            focusHeld = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            Log.line(TAG, "请求音频焦点 " + (focusHeld ? "成功" : "失败/" + r));
        } catch (Throwable t) {
            Log.line(TAG, "请求音频焦点异常 " + Log.stack(t));
        }
    }

    private void releaseFocus() {
        if (audioManager != null && focusRequest != null) {
            try {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } catch (Throwable ignored) {
            }
            focusRequest = null;
        }
        focusHeld = false;
    }

    // ---------- 通知 / 锁屏控制 ----------

    private void createChannel() {
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "朗读", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("朗读播放与锁屏控制");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private void ensureForeground() {
        try {
            Notification n = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
            foreground = true;
        } catch (Throwable t) {
            Log.line(TAG, "startForeground 失败 " + Log.stack(t));
        }
    }

    private void stopForegroundCompat() {
        if (!foreground) return;
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
        } catch (Throwable ignored) {
        }
        foreground = false;
    }

    private void updateNotification() {
        if (!foreground || closing) return;
        try {
            nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    private PendingIntent servicePi(int reqCode, String action) {
        Intent i = new Intent(this, TtsService.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, reqCode, i, flags);
    }

    private Notification buildNotification() {
        TtsController.State st = controller == null ? TtsController.State.PLAYING : controller.state();
        boolean initializing = starting || controller == null;
        boolean playing = initializing || st == TtsController.State.PLAYING;
        String title = bookTitle == null || bookTitle.isEmpty() ? "FreeReader 朗读" : bookTitle;
        String text;
        if (initializing) {
            text = "正在初始化语音引擎…";
        } else {
            Book b = controller.book();
            int si = controller.sectionIndex();
            String chapter = b == null ? "" : b.titleOf(si);
            String snippet = "";
            if (b != null && si >= 0 && si < b.sections.size()) {
                Section sec = b.sections.get(si);
                int a = Math.max(0, controller.sentenceStart());
                int e2 = Math.min(sec.flatText.length(), controller.sentenceEnd());
                if (e2 > a) {
                    snippet = sec.flatText.substring(a, e2);
                    if (snippet.length() > 36) snippet = snippet.substring(0, 36) + "…";
                    snippet = snippet.replace('\n', ' ');
                }
            }
            text = (st == TtsController.State.PAUSED ? "已暂停 · " : "") + chapter
                    + (snippet.isEmpty() ? "" : "：" + snippet);
        }
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent content = PendingIntent.getActivity(this, REQ_CONTENT,
                new Intent().setClassName(getPackageName(), "com.freereader.android.ui.ReaderActivity")
                        .putExtra("bookId", bookId)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                piFlags);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(content)
                .setDeleteIntent(servicePi(REQ_STOP, ACTION_STOP))
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(playing)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_previous, "上一句", servicePi(REQ_PREV, ACTION_PREV))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "暂停" : "继续", servicePi(REQ_TOGGLE, ACTION_TOGGLE))
                .addAction(android.R.drawable.ic_media_next, "下一句", servicePi(REQ_NEXT, ACTION_NEXT))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", servicePi(REQ_STOP, ACTION_STOP));
        try {
            Notification.MediaStyle style = new Notification.MediaStyle()
                    .setShowActionsInCompactView(0, 1, 2);
            if (session != null) style.setMediaSession(session.getSessionToken());
            b.setStyle(style);
        } catch (Throwable ignored) {
        }
        return b.build();
    }

    private void updateSession(TtsController.State st) {
        if (session == null) return;
        try {
            int ps = st == TtsController.State.PLAYING ? PlaybackState.STATE_PLAYING
                    : st == TtsController.State.PAUSED ? PlaybackState.STATE_PAUSED
                    : PlaybackState.STATE_STOPPED;
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            PlaybackState.Builder sb = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(ps, PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                            st == TtsController.State.PLAYING ? rate : 0f);
            session.setPlaybackState(sb.build());
        } catch (Throwable ignored) {
        }
    }

    private void notifyError(String message) {
        for (Listener l : new ArrayList<>(listeners)) l.onTtsError(message);
    }

    private void notifyStateIdleSafe() {
        for (Listener l : new ArrayList<>(listeners)) l.onTtsState(TtsController.State.IDLE);
    }

    // ---------- 进度落盘（朗读位置为准，与页面无关） ----------

    private void maybeSaveProgress() {
        long now = SystemClock.uptimeMillis();
        if (now - lastProgressSave < 2000) return;
        lastProgressSave = now;
        saveProgressNow();
    }

    private void saveProgressNow() {
        TtsController c = controller;
        Book b = c == null ? null : c.book();
        if (b == null || bookId.isEmpty() || io == null || io.isShutdown()) return;
        final String id = bookId;
        final int si = c.sectionIndex();
        final int anchor = c.sentenceStart();
        final float pct = (b.charsBefore(si) + anchor) * 100f / Math.max(1, b.totalChars());
        final LibraryStore st = store;
        if (st == null) return;
        io.execute(() -> {
            try {
                st.saveProgress(id, si, anchor, pct);
            } catch (Throwable t) {
                Log.line(TAG, "保存进度失败 " + t);
            }
        });
    }

    /** 收尾时同步拿位置（controller 马上要被置空）。 */
    private void saveProgressNowNow() {
        saveProgressNow();
    }

    private void shutdownIo() {
        final ExecutorService ex = io;
        final LibraryStore st = store;
        io = null;
        store = null;
        if (ex != null) {
            try {
                ex.execute(() -> {
                    if (st != null) {
                        try {
                            st.close();
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
            ex.shutdown();
        } else if (st != null) {
            try {
                st.close();
            } catch (Throwable ignored) {
            }
        }
    }
}