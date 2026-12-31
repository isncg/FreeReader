package com.freereader.android.store;

import android.content.Context;
import android.content.SharedPreferences;

import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.ir.Style;
import com.freereader.android.core.tts.TtsTuning;

/** 用户排版设置（全局一份，SharedPreferences）。 */
public final class Prefs {

    public static final int FONT_BUILTIN = 0;
    public static final int FONT_SYSTEM_SANS = 1;
    public static final int FONT_SYSTEM_SERIF = 2;

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("reader", Context.MODE_PRIVATE);
    }

    public int font() {
        return clampFont(sp.getInt("font", FONT_BUILTIN));
    }

    public void setFont(int v) {
        sp.edit().putInt("font", clampFont(v)).apply();
    }

    private static int clampFont(int v) {
        return v < 0 || v > 2 ? 0 : v;
    }

    public float fontSizeSp() {
        return clamp(sp.getFloat("fontSizeSp", 18f), 12f, 40f);
    }

    public void setFontSizeSp(float v) {
        sp.edit().putFloat("fontSizeSp", v).apply();
    }

    public float lineSpacing() {
        return clamp(sp.getFloat("lineSpacing", 1.6f), 1.1f, 2.6f);
    }

    public void setLineSpacing(float v) {
        sp.edit().putFloat("lineSpacing", v).apply();
    }

    public float indentEm() {
        return clamp(sp.getFloat("indentEm", 2f), 0f, 4f);
    }

    public void setIndentEm(float v) {
        sp.edit().putFloat("indentEm", v).apply();
    }

    public float marginHdp() {
        return clamp(sp.getFloat("marginHdp", 20f), 4f, 64f);
    }

    public void setMarginHdp(float v) {
        sp.edit().putFloat("marginHdp", v).apply();
    }

    public float marginVdp() {
        return clamp(sp.getFloat("marginVdp", 24f), 8f, 96f);
    }

    public void setMarginVdp(float v) {
        sp.edit().putFloat("marginVdp", v).apply();
    }

    public float paragraphSpacingEm() {
        return clamp(sp.getFloat("paraSpacingEm", 0f), 0f, 2f);
    }

    public void setParagraphSpacingEm(float v) {
        sp.edit().putFloat("paraSpacingEm", v).apply();
    }

    public int align() {
        int a = sp.getInt("align", Style.ALIGN_JUSTIFY);
        return a == Style.ALIGN_LEFT || a == Style.ALIGN_JUSTIFY ? a : Style.ALIGN_JUSTIFY;
    }

    public void setAlign(int v) {
        sp.edit().putInt("align", v).apply();
    }

    public int theme() {
        int t = sp.getInt("theme", 0);
        return t < 0 || t > 3 ? 0 : t;
    }

    public void setTheme(int v) {
        sp.edit().putInt("theme", v).apply();
    }

    /** 章节标题单独一页：false（默认）= 与下段同页。 */
    public boolean titleOwnPage() {
        return sp.getBoolean("titleOwnPage", false);
    }

    /** PDF 裁白边（默认开）。 */
    public boolean pdfCrop() {
        return sp.getBoolean("pdfCrop", true);
    }

    public void setPdfCrop(boolean v) {
        sp.edit().putBoolean("pdfCrop", v).apply();
    }

    /** PDF 强制横屏连续滚动（false 默认 = 跟随系统方向）。 */
    public boolean pdfLandscape() {
        return sp.getBoolean("pdfLandscape", false);
    }

    public void setPdfLandscape(boolean v) {
        sp.edit().putBoolean("pdfLandscape", v).apply();
    }

    /** PDF 默认缩放：false（默认）= 适页，true = 适宽。 */
    public boolean pdfFitWidth() {
        return sp.getBoolean("pdfFitWidth", false);
    }

    public void setPdfFitWidth(boolean v) {
        sp.edit().putBoolean("pdfFitWidth", v).apply();
    }

    public void setTitleOwnPage(boolean v) {
        sp.edit().putBoolean("titleOwnPage", v).apply();
    }

    public int sampleDone() {
        return sp.getInt("sampleDone", 0);
    }

    public void setSampleDone(int v) {
        sp.edit().putInt("sampleDone", v).apply();
    }

    /** 内置文件浏览器上次停留的目录。 */
    public String lastImportDir() {
        return sp.getString("lastImportDir", "");
    }

    public void setLastImportDir(String dir) {
        sp.edit().putString("lastImportDir", dir).apply();
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ---------- 朗读（TTS） ----------

    /** 旧版全局语速只作初始值；阅读栏和高级设置都写当前模型。 */
    public float ttsRate() {
        return ttsTuning(ttsModelId()).rate;
    }

    public void setTtsRate(float v) {
        sp.edit().putFloat("ttsRate." + ttsModelId(), clamp(v, 0.5f, 2.5f)).apply();
    }

    public TtsTuning ttsTuning(String id) {
        TtsTuning d = TtsTuning.DEFAULT;
        return new TtsTuning(sp.getFloat("ttsRate." + id, sp.getFloat("ttsRate", d.rate)),
                sp.getFloat("ttsNoise." + id, d.noiseScale),
                sp.getFloat("ttsNoiseW." + id, d.noiseScaleW),
                sp.getFloat("ttsSilence." + id, d.silenceScale));
    }

    public void setTtsTuning(String id, TtsTuning t) {
        sp.edit().putFloat("ttsRate." + id, t.rate)
                .putFloat("ttsNoise." + id, t.noiseScale)
                .putFloat("ttsNoiseW." + id, t.noiseScaleW)
                .putFloat("ttsSilence." + id, t.silenceScale).apply();
    }

    /** 当前朗读音色模型 id（TtsCatalog.Entry.id，模型数据目录名）；空串 = 自动取第一个已下载的。 */
    public String ttsModelId() {
        return sp.getString("ttsModelId", "");
    }

    public void setTtsModelId(String id) {
        sp.edit().putString("ttsModelId", id == null ? "" : id.trim()).apply();
    }

    /** 某个音色模型上次选的说话人 id（多说话人模型用；单说话人固定 0）。 */
    public int ttsSpeaker(String modelId) {
        if (modelId == null || modelId.isEmpty()) return 0;
        return Math.max(0, sp.getInt("ttsSpeaker." + modelId, 0));
    }

    public void setTtsSpeaker(String modelId, int sid) {
        if (modelId == null || modelId.isEmpty()) return;
        sp.edit().putInt("ttsSpeaker." + modelId, Math.max(0, sid)).apply();
    }

    /** 模型说话人数量缓存（加载模型后写入；0 = 还不知道）。 */
    public int ttsSpeakerCount(String modelId) {
        if (modelId == null || modelId.isEmpty()) return 0;
        return Math.max(0, sp.getInt("ttsSpeakers." + modelId, 0));
    }

    public void setTtsSpeakerCount(String modelId, int n) {
        if (modelId == null || modelId.isEmpty() || n <= 0) return;
        sp.edit().putInt("ttsSpeakers." + modelId, n).apply();
    }

    // ---------- AI 找书：保留原 API 配置，订阅凭证不进入 SharedPreferences ----------

    public boolean useChatGpt() {
        return sp.getBoolean("useChatGpt", false);
    }

    public void setUseChatGpt(boolean enabled) {
        sp.edit().putBoolean("useChatGpt", enabled).apply();
    }

    public AiConfig.Effort aiReasoningEffort(boolean subscription) {
        return AiConfig.Effort.fromId(sp.getString(subscription ? "chatGptReasoningEffort" : "aiReasoningEffort", ""));
    }

    public void setAiReasoningEffort(boolean subscription, AiConfig.Effort effort) {
        sp.edit().putString(subscription ? "chatGptReasoningEffort" : "aiReasoningEffort", effort.id).apply();
    }

    public boolean firstChatGptUse(String registrationId) {
        String key = "chatGptWelcome." + registrationId;
        if (sp.getBoolean(key, false)) return false;
        sp.edit().putBoolean(key, true).apply();
        return true;
    }

    public String chatGptModel() {
        return sp.getString("chatGptModel", ""); // 空 = 从当前授权可用列表自动选择
    }

    public void setChatGptModel(String model) {
        sp.edit().putString("chatGptModel", model).apply();
    }

    public String aiEndpoint() {
        return sp.getString("aiEndpoint", "https://api.deepseek.com");
    }

    public String aiKey() {
        return sp.getString("aiKey", "");
    }

    public String aiModel() {
        return sp.getString("aiModel", "deepseek-flash");
    }

    public void setAi(String endpoint, String key, String model) {
        sp.edit().putString("aiEndpoint", endpoint == null ? "" : endpoint.trim())
                .putString("aiKey", key == null ? "" : key.trim())
                .putString("aiModel", model == null ? "" : model.trim()).apply();
    }

    // ---------- 找书内置浏览器 UA（网盘在手机 UA 下跳 App 时切桌面） ----------

    public String uaMode() {
        return sp.getString("uaMode", "mobile");
    }

    public String uaCustom() {
        return sp.getString("uaCustom", "");
    }

    public void setUa(String mode, String custom) {
        sp.edit().putString("uaMode", mode == null || mode.isEmpty() ? "mobile" : mode.trim())
                .putString("uaCustom", custom == null ? "" : custom.trim()).apply();
    }

    // ---------- 书架分组：折叠的组 id（逗号分隔） ----------

    public String shelfCollapsed() {
        return sp.getString("shelfCollapsed", "");
    }

    public void setShelfCollapsed(String csv) {
        sp.edit().putString("shelfCollapsed", csv == null ? "" : csv).apply();
    }
}