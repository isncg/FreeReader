package com.freereader.android.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.freereader.android.core.tts.TtsCatalog;
import com.freereader.android.core.tts.TtsTuning;
import com.freereader.android.engine.TtsEngine;
import com.freereader.android.engine.TtsService;
import com.freereader.android.store.Prefs;

import java.util.Locale;
import java.util.function.IntFunction;

/** 滑块只改草稿；试听用独立引擎，不走书籍的游标、预读或进度回调。 */
final class TtsTuningDialog implements TtsEngine.Callback {
    private static final String SAMPLE = "清晨，街上的脚步声渐渐近了。他停下来，仔细听了听。";
    private final Activity activity;
    private final Prefs prefs;
    private final TtsCatalog.Entry model;
    private final TtsTuning saved;
    private final SeekBar speed, voice, rhythm, pause;
    private final Button before, after, stop;
    private final AudioManager audio;
    private AudioFocusRequest focus;
    private TtsEngine preview;
    private final Runnable cancelPreview = this::stopPreview;
    private final AlertDialog dialog;

    TtsTuningDialog(Activity activity, Prefs prefs, TtsCatalog.Entry model) {
        this.activity = activity;
        this.prefs = prefs;
        this.model = model;
        saved = prefs.ttsTuning(model.id);
        audio = activity.getSystemService(AudioManager.class);
        ScrollView scroll = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        scroll.addView(box);
        boolean vits = "vits".equals(model.kind);
        TextView hint = new TextView(activity);
        hint.setText(model.name + " · 仅保存到此模型\n"
                + (vits ? "稳定性越高，发音和节奏变化越小。\n" : "")
                + "自然停顿只调整已有的长停顿，不在字间插空。1× 保留原长。");
        box.addView(hint);
        speed = slider(box, "语速", 40, p -> String.format(Locale.US, "%.2f×", (p + 10) / 20f));
        IntFunction<String> percent = p -> String.format(Locale.US, "%.1f%%", p / 10f);
        voice = vits ? slider(box, "发音稳定性", 1000, percent) : null;
        rhythm = vits ? slider(box, "节奏稳定性", 1000, percent) : null;
        pause = slider(box, "自然停顿", 19, p -> (p + 1) / 10f + "×");
        showValues(saved);

        LinearLayout presets = new LinearLayout(activity);
        box.addView(presets);
        if (vits) button(presets, "清晰预设", v -> showValues(TtsTuning.CLEAR));
        button(presets, "恢复默认", v -> showValues(TtsTuning.DEFAULT));
        TextView sample = new TextView(activity);
        sample.setText("「" + SAMPLE + "」\n试听会暂停正文，返回阅读页点「继续」即可。");
        sample.setPadding(0, pad / 2, 0, pad / 2);
        box.addView(sample);
        LinearLayout actions = new LinearLayout(activity);
        box.addView(actions);
        before = button(actions, "试听原设置", v -> play(saved, "原设置"));
        after = button(actions, "试听新设置", v -> play(draft(), "新设置"));
        stop = button(box, "停止试听", v -> stopPreview());
        stop.setVisibility(View.GONE);
        dialog = new AlertDialog.Builder(activity).setTitle("高级朗读设置").setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    stopPreview();
                    TtsTuning t = draft();
                    prefs.setTtsTuning(model.id, t);
                    if (t.noiseScale != saved.noiseScale || t.noiseScaleW != saved.noiseScaleW
                            || t.silenceScale != saved.silenceScale) {
                        TtsService.setModelPreference(activity, model.id);
                    } else if (t.rate != saved.rate && TtsService.get() != null) {
                        TtsService.get().setRate(t.rate);
                    }
                }).setOnDismissListener(d -> stopPreview()).create();
    }

    void show() { dialog.show(); }
    void dismiss() { dialog.dismiss(); }

    private SeekBar slider(LinearLayout box, String name, int max, IntFunction<String> label) {
        TextView title = new TextView(activity);
        box.addView(title);
        SeekBar bar = new SeekBar(activity);
        bar.setContentDescription(name);
        bar.setMax(max);
        bar.setKeyProgressIncrement(1);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                title.setText(name + "   " + label.apply(p));
            }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        title.setText(name + "   " + label.apply(0));
        box.addView(bar);
        return bar;
    }

    private Button button(LinearLayout parent, String label, View.OnClickListener action) {
        Button b = new Button(activity);
        b.setText(label);
        b.setOnClickListener(action);
        if (parent.getOrientation() == LinearLayout.HORIZONTAL) {
            parent.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        } else {
            parent.addView(b);
        }
        return b;
    }

    private void showValues(TtsTuning t) {
        speed.setProgress(t.speedStep());
        if (voice != null) voice.setProgress(t.voiceStability());
        if (rhythm != null) rhythm.setProgress(t.rhythmStability());
        pause.setProgress(t.pauseStep());
    }

    private TtsTuning draft() {
        return TtsTuning.fromSliders(speed.getProgress(),
                voice == null ? saved.voiceStability() : voice.getProgress(),
                rhythm == null ? saved.rhythmStability() : rhythm.getProgress(), pause.getProgress());
    }

    private void play(TtsTuning tuning, String label) {
        if (preview != null) return;
        before.setEnabled(false);
        after.setEnabled(false);
        stop.setText("正在准备" + label + " · 停止试听");
        stop.setVisibility(View.VISIBLE);
        preview = new TtsEngine(activity, this, model.id, prefs.ttsSpeaker(model.id), tuning);
        TtsService.beginPreview(cancelPreview);
        preview.init();
    }

    void stopPreview() {
        if (preview == null) return;
        TtsService.endPreview(cancelPreview);
        TtsEngine owner = preview;
        preview = null;
        owner.release();
        if (focus != null) {
            audio.abandonAudioFocusRequest(focus);
            focus = null;
        }
        before.setEnabled(true);
        after.setEnabled(true);
        stop.setVisibility(View.GONE);
    }

    @Override public void onReady(String engine, String voice, boolean offline) {
        TtsEngine owner = preview;
        if (owner == null) return;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0 && owner == preview) stopPreview();
                }).build();
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            onInitFailed("无法取得音频焦点，暂时不能试听");
            return;
        }
        if (owner == preview) owner.speak(SAMPLE, "preview");
    }

    @Override public void onUtteranceStart(String id) { stop.setText("停止试听"); }
    @Override public void onUtteranceDone(String id) { stopPreview(); }
    @Override public void onUtteranceError(String id, String message) { onInitFailed(message); }
    @Override public void onInitFailed(String message) {
        stopPreview();
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }
}
