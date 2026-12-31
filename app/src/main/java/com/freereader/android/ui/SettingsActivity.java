package com.freereader.android.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.finder.AgentSession;
import com.freereader.android.core.finder.UserAgents;
import com.freereader.android.diag.Log;
import com.freereader.android.diag.SampleDump;
import com.freereader.android.engine.TtsService;
import com.freereader.android.finder.AiHttp;
import com.freereader.android.finder.ChatGptAccount;
import com.freereader.android.store.Prefs;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 设置页（底部主菜单第三项）：AI 找书模型配置、找书内置浏览器 UA、朗读引擎、排版样张、关于。
 * 模型测试、ChatGPT 登录及订阅管理的联网逻辑均由 finder 提供。
 */
public final class SettingsActivity extends Activity {

    private Prefs prefs;
    private ExecutorService worker;
    private EditText eEndpoint;
    private EditText eKey;
    private EditText eModel;
    private TextView aiStatus;
    private ChatGptSettings subscription;
    private TextView uaLabel;
    private TextView engRow;
    private volatile boolean sampleRunning = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        worker = Executors.newSingleThreadExecutor();
        setContentView(buildUi());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        subscription.cancel("");
        worker.shutdownNow();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(10), dp(16), dp(6));
        TextView title = new TextView(this);
        title.setText("设置");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1A1A1A);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(header);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(18), dp(4), dp(18), dp(24));
        sv.addView(ll);
        root.addView(sv);

        // ---------- AI 找书模型 ----------
        addSection(ll, "AI 找书模型");
        RadioGroup modes = new RadioGroup(this);
        RadioButton api = new RadioButton(this);
        api.setId(View.generateViewId());
        api.setText("OpenAI 兼容 API（使用自己的 Key）");
        RadioButton plan = new RadioButton(this);
        plan.setId(View.generateViewId());
        plan.setText("ChatGPT 订阅");
        modes.addView(api);
        modes.addView(plan);
        ll.addView(modes);
        Button effort = new Button(this);
        effort.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        effort.setOnClickListener(v -> {
            boolean usePlan = prefs.useChatGpt();
            AiConfig.Effort[] levels = AiConfig.Effort.values();
            String[] labels = new String[levels.length];
            for (AiConfig.Effort level : levels) {
                labels[level.ordinal()] = level.id.isEmpty() ? level.label : level.label + "（" + level.id + "）";
            }
            new AlertDialog.Builder(this).setTitle("推理等级")
                    .setSingleChoiceItems(labels, prefs.aiReasoningEffort(usePlan).ordinal(), (d, which) -> {
                        prefs.setAiReasoningEffort(usePlan, levels[which]);
                        effort.setText("推理等级：" + levels[which].label + "  ▾");
                        d.dismiss();
                    }).setNegativeButton("取消", null).show();
        });
        ll.addView(effort);
        TextView effortHint = new TextView(this);
        effortHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        effortHint.setTextColor(0xFF666666);
        effortHint.setText("两种接入方式分别保存。等级越高，可能越慢、消耗更多额度。若模型不支持所选等级，请改回「跟随模型」。");
        ll.addView(effortHint);

        LinearLayout apiPanel = new LinearLayout(this);
        apiPanel.setOrientation(LinearLayout.VERTICAL);
        ll.addView(apiPanel);
        TextView tip = new TextView(this);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tip.setTextColor(0xFF666666);
        tip.setText("API Key 只保存在本机，并仅用于向你配置的服务鉴权。\n"
                + "默认 DeepSeek：https://api.deepseek.com ，模型 deepseek-flash。");
        apiPanel.addView(tip);

        eEndpoint = new EditText(this);
        eEndpoint.setHint("Endpoint（如 https://api.deepseek.com）");
        eEndpoint.setText(prefs.aiEndpoint());
        eEndpoint.setSingleLine(true);
        eEndpoint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        apiPanel.addView(eEndpoint);
        eKey = new EditText(this);
        eKey.setHint("API Key");
        eKey.setText(prefs.aiKey());
        eKey.setSingleLine(true);
        eKey.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        eKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        apiPanel.addView(eKey);
        eModel = new EditText(this);
        eModel.setHint("模型（如 deepseek-flash）");
        eModel.setText(prefs.aiModel());
        eModel.setSingleLine(true);
        eModel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        apiPanel.addView(eModel);

        LinearLayout aiBtnRow = new LinearLayout(this);
        aiBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button save = new Button(this);
        save.setText("保存");
        save.setAllCaps(false);
        save.setOnClickListener(v -> saveAi());
        aiBtnRow.addView(save);
        Button test = new Button(this);
        test.setText("测试连接");
        test.setAllCaps(false);
        test.setOnClickListener(v -> {
            saveAi();
            testAi();
        });
        aiBtnRow.addView(test);
        apiPanel.addView(aiBtnRow);

        aiStatus = new TextView(this);
        aiStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        aiStatus.setTextColor(0xFF666666);
        aiStatus.setText("模型：" + prefs.aiModel() + " @ " + prefs.aiEndpoint()
                + (prefs.aiKey().isEmpty() ? "（未配 key）" : ""));
        apiPanel.addView(aiStatus);
        subscription = new ChatGptSettings(this, prefs, worker);
        ll.addView(subscription);
        modes.setOnCheckedChangeListener((group, id) -> {
            boolean usePlan = id == plan.getId();
            if (prefs.useChatGpt() != usePlan) prefs.setUseChatGpt(usePlan);
            effort.setText("推理等级：" + prefs.aiReasoningEffort(usePlan).label + "  ▾");
            apiPanel.setVisibility(usePlan ? View.GONE : View.VISIBLE);
            subscription.activate(usePlan);
        });
        modes.check(prefs.useChatGpt() ? plan.getId() : api.getId());

        // ---------- 浏览器 UA ----------
        addSection(ll, "找书内置浏览器");
        uaLabel = new TextView(this);
        uaLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        uaLabel.setTextColor(0xFF222222);
        uaLabel.setText("浏览器 UA：" + UserAgents.label(prefs.uaMode()));
        ll.addView(uaLabel);
        TextView uaHint = new TextView(this);
        uaHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        uaHint.setTextColor(0xFF666666);
        uaHint.setText("有些网盘在手机 UA 下只给「打开 App」引导页，遇到时切到桌面 UA 可看网页版。");
        ll.addView(uaHint);
        Button uaBtn = new Button(this);
        uaBtn.setText("切换 UA…");
        uaBtn.setAllCaps(false);
        uaBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        uaBtn.setOnClickListener(v -> showUaDialog());
        ll.addView(uaBtn);

        // ---------- 朗读音色（内置开源引擎 + 模型数据） ----------
        addSection(ll, "朗读音色");
        engRow = new TextView(this);
        engRow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        engRow.setTextColor(0xFF222222);
        engRow.setPadding(0, dp(4), 0, dp(4));
        engRow.setClickable(true);
        engRow.setText("当前音色：" + TtsService.modelLabel(this));
        engRow.setOnClickListener(v -> openVoiceManage());
        ll.addView(engRow);
        TextView engHint = new TextView(this);
        engHint.setText("朗读由 App 内置的开源引擎（sherpa-onnx）完成，音色是纯数据模型文件（约 120–180 MB）。"
                + "在「音色管理」里下载、启用、切换或删除音色，可同时保留多个、随时切换，不用安装任何 APK。");
        engHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        engHint.setTextColor(0xFF666666);
        ll.addView(engHint);
        Button engDl = new Button(this);
        engDl.setText("音色管理…");
        engDl.setAllCaps(false);
        engDl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        engDl.setOnClickListener(v -> openVoiceManage());
        ll.addView(engDl);

        // ---------- 排版样张 ----------
        addSection(ll, "排版样张");
        TextView sampleHint = new TextView(this);
        sampleHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sampleHint.setTextColor(0xFF666666);
        sampleHint.setText("导出一份真机排版样张（每页 PNG + meta.json）到 下载/FreeReader/sample-<时间>/，用于核对断行/对齐/禁则/版心。");
        ll.addView(sampleHint);
        Button sampleBtn = new Button(this);
        sampleBtn.setText("生成样张");
        sampleBtn.setAllCaps(false);
        sampleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sampleBtn.setOnClickListener(v -> runSample());
        ll.addView(sampleBtn);

        // ---------- 关于 ----------
        addSection(ll, "关于");
        TextView about = new TextView(this);
        about.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        about.setTextColor(0xFF444444);
        about.setText("FreeReader v" + Log.version() + "\n"
                + "诊断日志：下载/FreeReaderLog.txt\n"
                + "书架与阅读完全离线；会联网的只有「找书」页、这里的「测试连接」，以及音色管理页点「下载」时下载音色模型文件。\n"
                + "朗读由 App 内置的开源引擎（sherpa-onnx，Apache-2.0）完成，只用下载到本机的离线中文音色模型。");
        ll.addView(about);

        Button licBtn = new Button(this);
        licBtn.setText("开源许可");
        licBtn.setAllCaps(false);
        licBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        licBtn.setOnClickListener(v -> showLicenses());
        ll.addView(licBtn);

        root.addView(BottomNav.create(this, BottomNav.TAB_SETTINGS),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    private static final String[][] LICENSES = {
            {"Noto Serif SC 子集（内置字体）· SIL OFL-1.1", "noto-serif-sc-OFL.txt"},
            {"sherpa-onnx 2.0.4 · Apache-2.0", "sherpa-onnx-LICENSE.txt"},
            {"ONNX Runtime · MIT", "onnxruntime-LICENSE.txt"},
            {"Kotlin standard library · Apache-2.0", "kotlin-stdlib-LICENSE.txt"},
    };

    /** 开源许可：列出随包分发的第三方组件，点进去读 assets/licenses 里的许可全文。 */
    private void showLicenses() {
        final String[] labels = new String[LICENSES.length];
        for (int i = 0; i < LICENSES.length; i++) labels[i] = LICENSES[i][0];
        new AlertDialog.Builder(this)
                .setTitle("开源许可")
                .setItems(labels, (d, which) -> showLicenseText(labels[which], LICENSES[which][1]))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showLicenseText(String title, String asset) {
        String text;
        try (java.io.InputStream in = getAssets().open("licenses/" + asset)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            text = bo.toString("UTF-8");
        } catch (Throwable t) {
            text = "读取许可文本失败：" + t;
        }
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(0xFF222222);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void addSection(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTextColor(0xFF2F6B4F);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(16), 0, dp(4));
        parent.addView(tv);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ---------- AI 模型 ----------

    private void saveAi() {
        prefs.setAi(eEndpoint.getText().toString(), eKey.getText().toString(), eModel.getText().toString());
        aiStatus.setText("模型：" + prefs.aiModel() + " @ " + prefs.aiEndpoint()
                + (prefs.aiKey().isEmpty() ? "（未配 key）" : ""));
        toast("已保存");
        Log.line("settings", "模型配置已更新");
    }

    private void testAi() {
        final AiConfig cfg = ChatGptAccount.config(this, prefs);
        aiStatus.setText("测试模型连接…");
        worker.execute(() -> {
            AiClient.Response r = AiClient.ping(cfg, new AiHttp());
            final String msg = r.ok
                    ? "连接成功：" + AgentSession.shorten(r.content, 40)
                    + "（" + r.promptTokens + "+" + r.completionTokens + " tokens）"
                    : "连接失败：" + r.error;
            Log.line("settings", "模型测试 ok=" + r.ok);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                aiStatus.setText(msg);
                toast(msg);
            });
        });
    }

    // ---------- 浏览器 UA ----------

    private void showUaDialog() {
        final String[] modes = {UserAgents.MODE_MOBILE, UserAgents.MODE_DESKTOP, UserAgents.MODE_CUSTOM};
        final String[] labels = {
                "手机（Android Chrome）— 默认",
                "桌面（Windows Chrome）— 网盘不跳 App，给网页版",
                "自定义…"};
        int checked = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(prefs.uaMode())) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("浏览器 UA")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    String mode = modes[which];
                    if (UserAgents.MODE_CUSTOM.equals(mode)) {
                        askCustomUa();
                        return;
                    }
                    prefs.setUa(mode, prefs.uaCustom());
                    afterUaChanged();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void askCustomUa() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        e.setHint("Mozilla/5.0 (…)");
        e.setText(prefs.uaCustom());
        int pad = dp(16);
        e.setPadding(pad, dp(8), pad, dp(8));
        new AlertDialog.Builder(this)
                .setTitle("自定义 UA")
                .setView(e)
                .setPositiveButton("保存", (d, w) -> {
                    String v = e.getText().toString().trim();
                    if (v.isEmpty()) {
                        toast("UA 不能为空");
                        return;
                    }
                    prefs.setUa(UserAgents.MODE_CUSTOM, v);
                    afterUaChanged();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void afterUaChanged() {
        String ua = UserAgents.resolve(prefs.uaMode(), prefs.uaCustom());
        uaLabel.setText("浏览器 UA：" + UserAgents.label(prefs.uaMode()));
        toast("已切换 浏览器 UA：" + UserAgents.label(prefs.uaMode()));
        Log.line("settings", "UA 切换 mode=" + prefs.uaMode() + " desktop=" + ua.contains("Windows NT"));
    }

    // ---------- 朗读引擎 / 音色管理 ----------

    private void openVoiceManage() {
        startActivity(new Intent(this, VoiceManageActivity.class));
    }

    @Override
    protected void onResume() {
        super.onResume();
        subscription.setForeground(true);
        if (prefs != null && engRow != null) {
            engRow.setText("当前音色：" + TtsService.modelLabel(this));
        }
    }

    @Override
    protected void onPause() {
        subscription.setForeground(false);
        super.onPause();
    }

    // ---------- 排版样张 ----------

    private void runSample() {
        if (sampleRunning) return;
        sampleRunning = true;
        toast("正在生成排版样张…");
        worker.execute(() -> {
            try {
                String rel = SampleDump.run(this);
                prefs.setSampleDone(SampleDump.SAMPLE_VERSION);
                runOnUiThread(() -> toast("样张已写入 下载/" + rel));
            } catch (Throwable t) {
                Log.line("sample", "样张生成失败 " + Log.stack(t));
                runOnUiThread(() -> toast("样张生成失败（详情见 下载/FreeReaderLog.txt）"));
            } finally {
                sampleRunning = false;
            }
        });
    }
}
