package com.freereader.android.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.freereader.android.core.tts.TtsCatalog;
import com.freereader.android.core.tts.VoiceCatalog;
import com.freereader.android.diag.Log;
import com.freereader.android.engine.TtsDownloads;
import com.freereader.android.engine.TtsEngine;
import com.freereader.android.engine.TtsService;
import com.freereader.android.store.Prefs;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 音色管理页：朗读引擎（sherpa-onnx）在 App 里，音色 = 纯数据模型文件（下载到私有目录即可用）。
 * 每条音色标明名字、下载状态、启用状态；可同时下载/保留多个，随时切换，不用安装 APK、不用卸载旧音色。
 *
 *  - 顶部：当前音色 + 占用空间。
 *  - 列表：17 个中文离线音色模型 → [下载]（App 内下载，逐文件断点续传）→ [启用]（正在朗读时从当前句重开）→ [删除]。
 *
 * 网络只在点「下载」时发生（复用 finder 包网络层）；阅读主链路不联网。
 */
public final class VoiceManageActivity extends Activity {

    private static final String TAG = "tts";
    private static final int CARD_BG = 0xFFF7F7F7;
    private static final int ACCENT = 0xFF2F6B4F;
    private static final int CHIP_BG = 0xFFE6EFEA;

    private Prefs prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView currentHint;
    private LinearLayout speakerRow;
    private TextView speakerInfo;
    private TextView speakerBtn;
    private TextView tuningBtn;
    private TtsTuningDialog tuningDialog;
    private volatile boolean probingSpeakers = false;
    private String probedFor = "";
    private TextView catalogNotice;
    private LinearLayout catalogBox;
    private boolean resumed = false;
    private final Map<String, CatRow> catRows = new LinkedHashMap<>();

    private static final class CatRow {
        TextView dl;
        TextView en;
        TextView btn;
        TextView del;
        String lastDl = "";
        String lastEn = "";
        String lastBtn = "";
        boolean lastBtnEnabled = true;
        boolean lastDelVisible = false;
    }

    private static final class CatState {
        int state = TtsCatalog.ST_NONE;
        boolean downloaded = false;
        boolean active = false;
        String dlText = "";
        String enText = "";
        String btnText = "";
        boolean btnEnabled = true;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            refreshCatalog();
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        setContentView(buildUi());
        buildCatalogRows();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        refreshCatalog();
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        if (tuningDialog != null) tuningDialog.stopPreview();
        ui.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        if (tuningDialog != null) tuningDialog.dismiss();
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private static boolean abiOk() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis != null) {
            for (String a : abis) {
                if (a != null && a.contains("arm64")) return true;
            }
        }
        return false;
    }

    // ---------- 界面骨架 ----------

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(10), dp(10), dp(16), dp(6));
        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        back.setTextColor(0xFF1A1A1A);
        back.setPadding(dp(10), dp(2), dp(12), dp(2));
        back.setClickable(true);
        back.setContentDescription("返回");
        back.setOnClickListener(v -> finish());
        header.addView(back);
        TextView title = new TextView(this);
        title.setText("音色管理");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1A1A1A);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(header);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(16), dp(4), dp(16), dp(28));
        sv.addView(ll);
        root.addView(sv);

        addSection(ll, "当前音色");
        currentHint = new TextView(this);
        currentHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        currentHint.setTextColor(0xFF333333);
        currentHint.setText("正在读取…");
        ll.addView(currentHint);

        speakerRow = new LinearLayout(this);
        speakerRow.setOrientation(LinearLayout.HORIZONTAL);
        speakerRow.setGravity(Gravity.CENTER_VERTICAL);
        speakerRow.setPadding(0, dp(4), 0, 0);
        speakerRow.setVisibility(View.GONE);
        speakerInfo = new TextView(this);
        speakerInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        speakerInfo.setTextColor(0xFF555555);
        speakerRow.addView(speakerInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        speakerBtn = chip("选择说话人…");
        speakerBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
        speakerRow.addView(speakerBtn);
        speakerBtn.setOnClickListener(v -> onChooseSpeaker());
        ll.addView(speakerRow);
        tuningBtn = chip("高级朗读设置…");
        tuningBtn.setOnClickListener(v -> {
            TtsCatalog.Entry active = TtsCatalog.find(TtsService.resolveActiveModel(this));
            if (active == null) return;
            tuningDialog = new TtsTuningDialog(this, prefs, active);
            tuningDialog.show();
        });
        ll.addView(tuningBtn);

        addSection(ll, "可下载音色（离线中文 · 纯数据模型）");
        catalogNotice = new TextView(this);
        catalogNotice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        catalogNotice.setTextColor(0xFF666666);
        catalogNotice.setText("朗读由 App 内置的开源引擎（sherpa-onnx）完成，音色是纯数据的模型文件（约 120–180 MB），"
                + "下载到 App 私有目录后即可用，不用安装 APK、不用卸载旧音色；可同时保留多个、随时切换。\n"
                + "点「下载」由 App 直接下载（可取消/续传），下载完成点「启用」，正在朗读时会从当前句用新音色重开。");
        ll.addView(catalogNotice);
        catalogBox = new LinearLayout(this);
        catalogBox.setOrientation(LinearLayout.VERTICAL);
        catalogBox.setPadding(0, dp(6), 0, 0);
        ll.addView(catalogBox);

        TextView foot = new TextView(this);
        foot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        foot.setTextColor(0xFF888888);
        foot.setPadding(0, dp(14), 0, 0);
        foot.setText("引擎：sherpa-onnx " + TtsCatalog.VERSION + "（Apache-2.0，onnxruntime MIT，kotlin-stdlib Apache-2.0）；"
                + "模型来自 hf-mirror（csukuangfj 模型仓库）与 sherpa-onnx 的 vocoder 发布页，不随 App 分发，"
                + "由你点「下载」自行获取；每条下方标注了来源地址与许可（社区音色仓库未声明许可）。\n"
                + "只有点「下载」时联网；下载记录在 下载/FreeReaderLog.txt 的 [tts] 段。");
        ll.addView(foot);
        return root;
    }

    private void addSection(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTextColor(ACCENT);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(16), 0, dp(4));
        parent.addView(tv);
    }

    private TextView chip(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(ACCENT);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setBackgroundColor(CHIP_BG);
        tv.setPadding(dp(10), dp(5), dp(10), dp(5));
        tv.setClickable(true);
        return tv;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundColor(CARD_BG);
        c.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        c.setLayoutParams(lp);
        return c;
    }

    // ---------- 列表 ----------

    private void buildCatalogRows() {
        catalogBox.removeAllViews();
        catRows.clear();
        for (final TtsCatalog.Entry e : TtsCatalog.all()) {
            LinearLayout c = card();
            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = new TextView(this);
            name.setText(e.name);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setTextColor(0xFF1A1A1A);
            titleRow.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (e.recommended) {
                TextView rec = new TextView(this);
                rec.setText("推荐");
                rec.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                rec.setTextColor(ACCENT);
                titleRow.addView(rec);
            }
            c.addView(titleRow);

            TextView detail = new TextView(this);
            detail.setText(e.detail + " · 约 " + e.sizeLabel());
            detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            detail.setTextColor(0xFF777777);
            c.addView(detail);

            // 模型是运行期用户自行下载的纯数据文件：标出来源与许可（仓库未声明也要如实写）
            TextView lic = new TextView(this);
            lic.setText("来源：" + e.sourceUrl + "\n许可：" + e.license);
            lic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            lic.setTextColor(0xFF999999);
            c.addView(lic);

            TextView dl = new TextView(this);
            dl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            dl.setTextColor(0xFF333333);
            dl.setPadding(0, dp(4), 0, 0);
            c.addView(dl);

            LinearLayout bottom = new LinearLayout(this);
            bottom.setOrientation(LinearLayout.HORIZONTAL);
            bottom.setGravity(Gravity.CENTER_VERTICAL);
            bottom.setPadding(0, dp(4), 0, 0);
            TextView en = new TextView(this);
            en.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            en.setTextColor(0xFF555555);
            bottom.addView(en, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView del = chip("删除");
            del.setPadding(dp(8), dp(4), dp(8), dp(4));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.leftMargin = dp(6);
            bottom.addView(del, dlp);
            del.setOnClickListener(v -> confirmDelete(e));

            TextView btn = chip("下载");
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.leftMargin = dp(6);
            bottom.addView(btn, blp);
            btn.setOnClickListener(v -> onAction(e));
            c.addView(bottom);

            catalogBox.addView(c);
            CatRow cr = new CatRow();
            cr.dl = dl;
            cr.en = en;
            cr.btn = btn;
            cr.del = del;
            catRows.put(e.id, cr);
        }
        refreshCatalog();
    }

    private CatState stateOf(TtsCatalog.Entry e, Set<String> downloaded, String activeId) {
        CatState cs = new CatState();
        TtsDownloads.Status ds = TtsDownloads.status(this, e);
        cs.downloaded = downloaded.contains(e.id);
        cs.active = cs.downloaded && e.id.equals(activeId);
        if (cs.downloaded) {
            cs.state = TtsCatalog.ST_DOWNLOADED;
        } else if (ds.state == TtsCatalog.ST_DOWNLOADING) {
            cs.state = TtsCatalog.ST_DOWNLOADING;
        } else if (ds.state == TtsCatalog.ST_FAILED) {
            cs.state = TtsCatalog.ST_FAILED;
        } else {
            cs.state = TtsCatalog.ST_NONE;
        }
        if (cs.downloaded) {
            cs.dlText = VoiceCatalog.downloadStatus(true, cs.state, ds.got, ds.total, e.sizeBytes);
        } else if (cs.state == TtsCatalog.ST_FAILED) {
            cs.dlText = "下载状态：下载失败（" + (ds.error.isEmpty() ? "网络错误" : ds.error) + "）";
        } else if (cs.state == TtsCatalog.ST_NONE && ds.got > 0) {
            cs.dlText = "下载状态：未完成（已有 " + TtsCatalog.sizeLabel(ds.got) + " / "
                    + TtsCatalog.sizeLabel(e.sizeBytes) + "，点「下载」续传）";
        } else {
            cs.dlText = "下载状态：" + TtsCatalog.downloadStatusText(cs.state, ds.got, ds.total, e.sizeBytes);
        }
        cs.enText = "启用状态：" + TtsCatalog.enabledStatusText(cs.active);
        switch (cs.state) {
            case TtsCatalog.ST_DOWNLOADING:
                cs.btnText = "取消";
                break;
            case TtsCatalog.ST_FAILED:
                cs.btnText = "重试";
                break;
            case TtsCatalog.ST_DOWNLOADED:
                cs.btnText = cs.active ? "使用中" : "启用";
                cs.btnEnabled = !cs.active;
                break;
            default:
                cs.btnText = "下载";
                break;
        }
        return cs;
    }

    private static void setIfChanged(TextView tv, String s) {
        if (!s.equals(tv.getText().toString())) tv.setText(s);
    }

    private void refreshCatalog() {
        if (catalogBox == null) return;
        boolean ok = abiOk();
        List<String> ids = TtsDownloads.downloadedIds(this);
        Set<String> downloaded = new HashSet<>(ids);
        String activeId = VoiceCatalog.effectiveModel(prefs.ttsModelId(), ids);
        if (!activeId.isEmpty() && !activeId.equals(prefs.ttsModelId())) {
            // 偏好模型不在/被删：自动选中的那个写回偏好，界面与朗读一致
            prefs.setTtsModelId(activeId);
        }
        TtsCatalog.Entry activeEntry = TtsCatalog.find(activeId);
        long totalBytes = 0;
        for (TtsCatalog.Entry e : TtsCatalog.all()) {
            if (downloaded.contains(e.id)) totalBytes += e.sizeBytes;
        }
        String cur;
        if (!ok) {
            cur = "当前设备不是 arm64（内嵌朗读引擎只带 arm64-v8a 原生库），无法使用朗读。";
        } else if (activeEntry == null) {
            cur = "还没有下载任何音色。在下面选一个音色点「下载」，下载完成后点「启用」即可朗读。\n"
                    + "注意：模型约 120–180 MB 一个，只保留当前要用的音色更省空间。";
        } else {
            cur = "当前音色：" + activeEntry.name + "（使用中）\n"
                    + "已下载音色 " + downloaded.size() + " 个，占用 " + TtsCatalog.sizeLabel(totalBytes) + "。"
                    + "点其它音色的「启用」立即切换（正在朗读时会从当前句用新音色重开）。";
        }
        setIfChanged(currentHint, cur);
        if (!ok) {
            setIfChanged(catalogNotice, "当前设备不是 arm64，无法使用内嵌朗读引擎（仅 arm64-v8a）。");
        }
        refreshSpeakerRow(activeEntry, activeId);
        tuningBtn.setVisibility(ok && activeEntry != null ? View.VISIBLE : View.GONE);
        for (TtsCatalog.Entry e : TtsCatalog.all()) {
            CatRow row = catRows.get(e.id);
            if (row == null) continue;
            CatState cs = stateOf(e, downloaded, activeId);
            if (!cs.dlText.equals(row.lastDl)) {
                row.lastDl = cs.dlText;
                row.dl.setText(cs.dlText);
                row.dl.setTextColor(cs.state == TtsCatalog.ST_FAILED ? 0xFFB0413E : 0xFF333333);
            }
            if (!cs.enText.equals(row.lastEn)) {
                row.lastEn = cs.enText;
                row.en.setText(cs.enText);
                row.en.setTextColor(cs.active ? ACCENT : 0xFF555555);
            }
            if (!cs.btnText.equals(row.lastBtn)) {
                row.lastBtn = cs.btnText;
                row.btn.setText(cs.btnText);
            }
            boolean enabled = cs.btnEnabled && ok;
            if (enabled != row.lastBtnEnabled) {
                row.lastBtnEnabled = enabled;
                row.btn.setEnabled(enabled);
                row.btn.setAlpha(enabled ? 1f : 0.45f);
            }
            boolean showDel = cs.downloaded || cs.state == TtsCatalog.ST_FAILED;
            if (showDel != row.lastDelVisible) {
                row.lastDelVisible = showDel;
                row.del.setVisibility(showDel ? View.VISIBLE : View.GONE);
            }
        }
    }

    // ---------- 操作 ----------

    private void onAction(TtsCatalog.Entry e) {
        TtsDownloads.Status ds = TtsDownloads.status(this, e);
        boolean downloaded = TtsDownloads.isComplete(this, e);
        String activeId = VoiceCatalog.effectiveModel(prefs.ttsModelId(), TtsDownloads.downloadedIds(this));
        if (downloaded) {
            if (e.id.equals(activeId)) return;
            enable(e);
            return;
        }
        if (ds.state == TtsCatalog.ST_DOWNLOADING) {
            TtsDownloads.cancel(this, e.id);
            Log.line(TAG, "音色下载取消（界面） id=" + e.id);
            refreshCatalog();
            return;
        }
        if (!abiOk()) {
            toast("当前设备不是 arm64，无法使用这些音色");
            return;
        }
        TtsDownloads.clearFailure(e.id);
        TtsDownloads.Status st = TtsDownloads.start(this, e);
        if (!st.error.isEmpty()) {
            toast(st.error);
        } else {
            toast("开始下载：" + e.name + "（约 " + e.sizeLabel() + "），可离开本页继续下载");
        }
        refreshCatalog();
    }

    private void enable(TtsCatalog.Entry e) {
        if (!TtsDownloads.isComplete(this, e)) {
            toast("音色文件不完整，请重新下载");
            refreshCatalog();
            return;
        }
        prefs.setTtsModelId(e.id);
        TtsService.setModelPreference(this, e.id);
        Log.line(TAG, "界面启用音色模型 id=" + e.id);
        toast("已启用：" + e.name + "（正在朗读会从当前句用新音色重开）");
        refreshCatalog();
    }

    private void refreshSpeakerRow(TtsCatalog.Entry activeEntry, String activeId) {
        if (speakerRow == null) return;
        if (activeEntry == null) {
            speakerRow.setVisibility(View.GONE);
            return;
        }
        speakerRow.setVisibility(View.VISIBLE);
        int count = TtsService.speakerCount(this);
        int sid = TtsService.speaker(this);
        if (count > 0 && sid >= count) sid = count - 1;
        if (count > 1) {
            setIfChanged(speakerInfo, "说话人：" + sid + " / " + count + "（这个音色有 " + count + " 个说话人可选）");
            speakerBtn.setText("选择说话人…");
            speakerBtn.setVisibility(View.VISIBLE);
        } else if (count == 1) {
            setIfChanged(speakerInfo, "说话人：0 / 1（单说话人音色，没有其它可选）");
            speakerBtn.setVisibility(View.GONE);
        } else {
            setIfChanged(speakerInfo, "说话人：已选 " + sid + "（正在读取这个音色的说话人数量…）");
            speakerBtn.setText("选择说话人…");
            speakerBtn.setVisibility(View.VISIBLE);
            startSpeakerProbe(activeId);
        }
    }

    private void startSpeakerProbe(final String modelId) {
        if (modelId == null || modelId.isEmpty()) return;
        if (probingSpeakers || modelId.equals(probedFor)) return;
        probingSpeakers = true;
        probedFor = modelId;
        new Thread(() -> {
            final int n = TtsEngine.probeSpeakerCount(getApplicationContext(), modelId);
            probingSpeakers = false;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                refreshCatalog();
                if (n <= 1 && n > 0) {
                    // 单说话人：不用提示
                }
            });
        }, "tts-speakers").start();
    }

    private void onChooseSpeaker() {
        final String activeId = VoiceCatalog.effectiveModel(prefs.ttsModelId(), TtsDownloads.downloadedIds(this));
        if (activeId.isEmpty()) {
            toast("先下载并启用一个音色");
            return;
        }
        int count = TtsService.speakerCount(this);
        if (count <= 0) {
            toast(probingSpeakers ? "正在读取说话人数量…" : "正在读取说话人数量，稍后再点");
            startSpeakerProbe(activeId);
            return;
        }
        if (count == 1) {
            toast("这个音色只有一个说话人，没有其它可选");
            return;
        }
        final int cur = Math.max(0, Math.min(TtsService.speaker(this), count - 1));
        CharSequence[] items = new CharSequence[count];
        for (int i = 0; i < count; i++) items[i] = "说话人 " + i;
        new AlertDialog.Builder(this)
                .setTitle("选择说话人（" + count + " 个可选）")
                .setSingleChoiceItems(items, cur, (d, which) -> {
                    TtsService.setSpeakerPreference(this, which);
                    Log.line(TAG, "界面切换说话人 → " + which + " / " + count);
                    toast("已切换说话人：" + which + (TtsService.get() != null ? "（正在朗读会从当前句重读）" : ""));
                    d.dismiss();
                    refreshCatalog();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDelete(final TtsCatalog.Entry e) {
        String activeId = VoiceCatalog.effectiveModel(prefs.ttsModelId(), TtsDownloads.downloadedIds(this));
        boolean active = e.id.equals(activeId);
        String msg = "删除「" + e.name + "」的模型文件（约 " + e.sizeLabel() + "）？"
                + (active ? "\n\n这是当前音色，删除后需要重新下载或启用其它音色才能朗读。" : "");
        new AlertDialog.Builder(this)
                .setTitle("删除音色文件")
                .setMessage(msg)
                .setPositiveButton("删除", (d, w) -> {
                    if (active) {
                        if (TtsService.get() != null) TtsService.stopReading(this);
                        prefs.setTtsModelId("");
                        TtsService.setModelPreference(this, "");
                    }
                    TtsDownloads.deleteModel(this, e.id);
                    Log.line(TAG, "界面删除音色模型 id=" + e.id);
                    toast("已删除：" + e.name);
                    refreshCatalog();
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
