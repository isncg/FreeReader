package com.freereader.android.finder;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.URLSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.freereader.android.core.finder.AgentTranscript;
import com.freereader.android.core.finder.Candidate;

import java.util.ArrayList;
import java.util.List;

/**
 * 找书会话（消息列表）的渲染：把 AgentTranscript 的行画成 DeepSeek Harness / Codex 风格的转录。
 *  - 用户行：右侧气泡（DeepSeek 风格）；
 *  - 步骤组头：`▸/▾ 第 2 步 · 打开网页 ×1、点击链接 ×2`，点击折叠/展开（Harness 的 disclosure row）；
 *  - 工具行：`└ 打开 bing.com/search?q=…` 缩进一行（Codex 式），运行中蓝色、失败红色标「失败」、中断标「已中断」，
 *    点击展开参数与结果摘要；
 *  - 模型文字/思考：独立成行（流程折叠不隐藏回复），思考用灰斜体；
 *  - 结果行：标题 + 说明 + 候选列表（点候选走宿主回调）；
 *  - 提示行：居中灰字。
 */
public final class TranscriptAdapter extends BaseAdapter {

    public interface Host {
        void onRowTap(AgentTranscript.Row row);

        void onCandidateTap(Candidate c);

        /** 点自己的消息气泡：编辑并重新发送。 */
        default void onUserTap(AgentTranscript.Row row) {
        }
    }

    private static final int C_TEXT = 0xFF1A1A1A;
    private static final int C_SUB = 0xFF555555;
    private static final int C_MUTED = 0xFF8A8A8A;
    private static final int C_BLUE = 0xFF1A73E8;
    private static final int C_FAIL = 0xFFB3261E;
    private static final int C_OK = 0xFF1B5E20;
    private static final int C_USER_TEXT = 0xFF12335C;
    private static final int C_USER_BG = 0xFFDCECFB;
    private static final int C_DETAIL_BG = 0xFFF4F5F7;

    private final Context ctx;
    private final Host host;
    private final java.util.HashMap<Integer, Bitmap> bmpCache = new java.util.HashMap<>(); // 用户气泡图片缩略图缓存
    private final AgentTranscript transcript;
    private final List<AgentTranscript.Row> rows = new ArrayList<>();

    public TranscriptAdapter(Context ctx, AgentTranscript transcript, Host host) {
        this.ctx = ctx;
        this.transcript = transcript;
        this.host = host;
    }

    public void refresh() {
        rows.clear();
        rows.addAll(transcript.visibleRows());
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return rows.size();
    }

    @Override
    public Object getItem(int pos) {
        return rows.get(pos);
    }

    @Override
    public long getItemId(int pos) {
        return rows.get(pos).id;
    }

    @Override
    public View getView(int pos, View convertView, ViewGroup parent) {
        AgentTranscript.Row r = rows.get(pos);
        switch (r.kind) {
            case AgentTranscript.KIND_USER:
                return userView(r);
            case AgentTranscript.KIND_STEP:
                return new View(ctx); // 轮次组头不显示（数据里仍保留用于分组汇总）
            case AgentTranscript.KIND_TOOL:
                return toolView(r);
            case AgentTranscript.KIND_ASSISTANT:
                return assistantView(r);
            case AgentTranscript.KIND_RESULT:
                return resultView(r);
            default:
                return noticeView(r);
        }
    }

    // ---------- 各类行 ----------

    /** 用户发的图片 data URL → Bitmap（缓存，避免滚动重复解码）。 */
    private Bitmap imgThumb(String dataUrl) {
        if (dataUrl == null || dataUrl.isEmpty()) return null;
        int key = dataUrl.hashCode();
        Bitmap cached = bmpCache.get(key);
        if (cached != null) return cached;
        try {
            int comma = dataUrl.indexOf(',');
            String b64 = comma >= 0 ? dataUrl.substring(comma + 1) : dataUrl;
            byte[] bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (b != null) {
                if (bmpCache.size() > 12) bmpCache.clear();
                bmpCache.put(key, b);
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    private View userView(AgentTranscript.Row r) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.END);
        wrap.setPadding(dp(44), dp(8), dp(12), dp(4));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(C_USER_BG);

        String textVal = r.text == null ? "" : r.text;
        boolean hasText = !textVal.trim().isEmpty();
        if (!r.images.isEmpty()) {
            // 图片直接以缩略图显示在气泡里（可附文字），点一下仍可编辑重发
            LinearLayout bubble = new LinearLayout(ctx);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setPadding(dp(6), dp(6), dp(6), hasText ? dp(8) : dp(6));
            bubble.setBackground(bg);
            for (String du : r.images) {
                Bitmap bm = imgThumb(du);
                if (bm == null) continue;
                ImageView iv = new ImageView(ctx);
                iv.setImageBitmap(bm);
                iv.setAdjustViewBounds(true);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setMaxWidth(dp(180));
                iv.setMaxHeight(dp(240));
                iv.setPadding(dp(2), dp(2), dp(2), dp(2));
                iv.setOnClickListener(v -> host.onUserTap(r));
                bubble.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            if (hasText) {
                TextView tv = new TextView(ctx);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                tv.setTextColor(C_USER_TEXT);
                tv.setText(textVal);
                tv.setPadding(dp(6), dp(4), dp(6), 0);
                bubble.addView(tv);
            }
            bubble.setOnClickListener(v -> host.onUserTap(r));
            wrap.addView(bubble, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return wrap;
        }

        TextView tv = new TextView(ctx);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTextColor(C_USER_TEXT);
        tv.setText(textVal);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        tv.setBackground(bg);
        tv.setOnClickListener(v -> host.onUserTap(r)); // 点一下可编辑并重发
        wrap.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private View toolView(AgentTranscript.Row r) {
        LinearLayout        ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(18), dp(2), dp(12), dp(2));

        LinearLayout line = new LinearLayout(ctx);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);

        TextView glyph = text("└", 12, C_MUTED, false);
        glyph.setWidth(dp(16));
        line.addView(glyph);

        int titleColor;
        if (r.state == AgentTranscript.STATE_RUNNING) titleColor = C_BLUE;
        else if (r.state == AgentTranscript.STATE_FAIL) titleColor = C_FAIL;
        else if (r.state == AgentTranscript.STATE_STOPPED) titleColor = C_MUTED;
        else titleColor = 0xFF333333;
        TextView title = text(r.title, 13, titleColor, r.state == AgentTranscript.STATE_RUNNING);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String state = stateLabel(r);
        if (!state.isEmpty()) {
            TextView st = text(state, 11, r.state == AgentTranscript.STATE_FAIL ? C_FAIL : C_MUTED, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(8), 0, 0, 0);
            line.addView(st, lp);
        }
        ll.addView(line);

        if (r.expanded) {
            TextView detail = text(AgentTranscript.detail(r), 11, C_SUB, false);
            detail.setTypeface(Typeface.MONOSPACE);
            detail.setLineSpacing(dp(1), 1f);
            detail.setPadding(dp(8), dp(6), dp(8), dp(6));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(6));
            bg.setColor(C_DETAIL_BG);
            detail.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(14), dp(3), 0, dp(4));
            ll.addView(detail, lp);
        } else if (r.state == AgentTranscript.STATE_FAIL) {
            // 折叠时也露出失败原因（Harness 的失败摘要行）
            TextView err = text(AgentTranscript.resultSummary(r.result), 11, C_FAIL, false);
            err.setSingleLine(true);
            err.setEllipsize(TextUtils.TruncateAt.END);
            err.setPadding(dp(14), 0, 0, dp(2));
            ll.addView(err);
        }

        ll.setOnClickListener(v -> host.onRowTap(r));
        return ll;
    }

    private View assistantView(AgentTranscript.Row r) {
        if (AgentTranscript.isThought(r)) {
            // 思考行：可折叠；新思考开始时上一次自动折叠（AgentTranscript.reasoning 负责）
            LinearLayout ll = new LinearLayout(ctx);
            ll.setOrientation(LinearLayout.VERTICAL);
            ll.setPadding(dp(14), dp(4), dp(14), dp(3));

            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView chev = text(r.expanded ? "▾" : "▸", 12, C_MUTED, false);
            chev.setWidth(dp(14));
            head.addView(chev);
            TextView label = text(r.expanded ? "思考" : "思考 · " + r.text.length() + " 字", 12, C_MUTED, false);
            label.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
            head.addView(label);
            ll.addView(head);

            if (r.expanded) {
                TextView body = text(r.text, 12, C_MUTED, false);
                body.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
                body.setLineSpacing(dp(2), 1f);
                body.setPadding(dp(14), dp(3), 0, dp(2));
                ll.addView(body);
            }
            ll.setOnClickListener(v -> host.onRowTap(r));
            return ll;
        }
        TextView tv = markdownView(r.text, 15, C_TEXT, dp(2));
        tv.setPadding(dp(14), dp(4), dp(14), dp(4));
        return tv;
    }

    /** Markdown 文本视图：粗/斜/删除线/代码/列表/标题/引用/可点链接（Message 的 md 完整显示）。 */
    private TextView markdownView(String md, float sizeSp, int color, float lineSpacingAddPx) {
        TextView tv = text("", sizeSp, color, false);
        CharSequence cs = MarkdownRenderer.render(md);
        tv.setText(cs);
        tv.setLineSpacing(lineSpacingAddPx, 1f);
        tv.setTextIsSelectable(true);
        if (cs instanceof Spanned && ((Spanned) cs).getSpans(0, cs.length(), URLSpan.class).length > 0) {
            tv.setMovementMethod(LinkMovementMethod.getInstance()); // 有链接时点链接打开
            tv.setFocusable(false);
        }
        return tv;
    }

    private View resultView(AgentTranscript.Row r) {
        if ("回答".equals(r.title)) {
            // 直接回答：当普通回复正文画，可长按选择复制
            LinearLayout ll = new LinearLayout(ctx);
            ll.setOrientation(LinearLayout.VERTICAL);
            ll.setPadding(dp(14), dp(6), dp(14), dp(10));
            TextView tv = markdownView(r.text == null ? "" : r.text, 15, C_TEXT, dp(4));
            ll.addView(tv);
            return ll;
        }
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(14), dp(10), dp(14), dp(8));

        int color = r.state == AgentTranscript.STATE_FAIL ? C_FAIL
                : (r.state == AgentTranscript.STATE_STOPPED ? C_SUB : C_OK);
        TextView title = text(r.title, 15, color, true);
        ll.addView(title);

        if (r.text != null && !r.text.isEmpty()) {
            TextView note = markdownView(r.text, 13, C_SUB, dp(2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(3), 0, 0);
            ll.addView(note, lp);
        }

        if (!r.candidates.isEmpty()) {
            TextView tip = text("点 txt 直链直接下载；网盘/其它格式会在页面里打开（登录由你本人操作）。", 11, C_MUTED, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(4), 0, dp(2));
            ll.addView(tip, lp);
            for (Candidate c : r.candidates) {
                ll.addView(candidateView(c));
            }
        } else if (r.state == AgentTranscript.STATE_FAIL) {
            TextView tip = text("检查右上角「设置」里的模型配置与网络后重试。", 11, C_MUTED, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(4), 0, 0);
            ll.addView(tip, lp);
        } else if (r.state == AgentTranscript.STATE_STOPPED) {
            TextView tip = text("可以换关键词（书名/作者）再找，或点右上角「页面」自己看当前页面。", 11, C_MUTED, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(4), 0, 0);
            ll.addView(tip, lp);
        }
        return ll;
    }

    private View candidateView(Candidate c) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(0, dp(8), 0, dp(6));

        TextView t = text(c.title == null ? "" : c.title, 16, C_TEXT, false);
        ll.addView(t);

        String fmt = com.freereader.android.core.finder.CandidateLinks.normalizeFormat(c.format, c.downloadUrl);
        String sub = (c.author == null || c.author.isEmpty() ? "未知作者" : c.author) + " · "
                + (fmt.isEmpty() ? "网页/未知格式" : fmt.toUpperCase(java.util.Locale.ROOT));
        if (c.needsLogin) sub += " · 网盘页（点开会把页面交给你登录）";
        TextView s = text(sub, 12, C_MUTED, false);
        s.setPadding(0, dp(2), 0, 0);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        ll.addView(s);

        TextView u = text(WebBrowser.hostOf(c.downloadUrl) + urlPath(c.downloadUrl), 11, 0xFF9A9A9A, false);
        u.setSingleLine(true);
        u.setEllipsize(TextUtils.TruncateAt.END);
        u.setPadding(0, dp(1), 0, 0);
        ll.addView(u);

        ll.setOnClickListener(v -> host.onCandidateTap(c));
        return ll;
    }

    private View noticeView(AgentTranscript.Row r) {
        TextView tv = text(r.text, 12, 0xFF7A6A00, false);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(16), dp(5), dp(16), dp(5));
        return tv;
    }

    // ---------- 工具 ----------

    private static String stateLabel(AgentTranscript.Row r) {
        switch (r.state) {
            case AgentTranscript.STATE_RUNNING: return "进行中…";
            case AgentTranscript.STATE_FAIL: return "失败";
            case AgentTranscript.STATE_STOPPED: return "已中断";
            default: return "";
        }
    }

    /** 只留路径部分（host 已单独显示），过长截断。 */
    private static String urlPath(String url) {
        if (url == null) return "";
        int i = url.indexOf("://");
        int slash = url.indexOf('/', i < 0 ? 0 : i + 3);
        if (slash < 0) return "";
        String p = url.substring(slash);
        if (p.length() > 48) p = p.substring(0, 48) + "…";
        return p;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(s == null ? "" : s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private int dp(float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
