package com.freereader.android.core.excerpt;

import java.util.List;

/**
 * 编辑摘抄文件里的条目（纯 Java，给 AI 的 edit_excerpt 工具用）：
 * 跨页续写（append 把下一页的文字接在该条末尾）、整段改写（text）、改备注（note）、删除（delete）。
 * 每次编辑都遵守版权上限（改完仍 ≤ MAX_CHARS）并保留原摘抄时间与顺序。
 */
public final class ExcerptEditor {

    private ExcerptEditor() {
    }

    public static final class Result {
        public boolean ok;
        public String error = "";
        public boolean deleted;
        public String sourceKey = "";
        /** 被修改/删除的条目（导出文件同步用）。 */
        public Excerpt entry;
        /** 编辑后该来源剩余条目数。 */
        public int remaining;
    }

    /**
     * @param selector 书名 / 文件名 / 网址 / 页面标题（见 ExcerptReview.findSource）
     * @param index    该文件里的第 index 条（从 1 开始，按时间正序 = 文件顺序）
     * @param text     新正文（整段替换；空 = 不改正文）
     * @param append   追加到当前正文末尾的文字（直接拼接，不自动加分隔符；空 = 不追加）
     * @param note     新备注（空 = 不改备注）
     * @param delete   true = 删除该条（忽略 text/append/note）
     */
    public static Result apply(ExcerptStore store, String selector, int index, String text, String append,
                               String note, boolean delete) {
        Result r = new Result();
        List<Excerpt> all = store.list();
        Excerpt ref = ExcerptReview.findSource(all, selector);
        if (ref == null) {
            r.error = "没有找到匹配的摘抄文件：" + (selector == null ? "" : selector.trim())
                    + "（可先调用 read_excerpts 列出全部文件）";
            return r;
        }
        List<Excerpt> asc = ExcerptReview.entriesOf(all, ref);
        if (index < 1 || index > asc.size()) {
            r.error = "第 " + index + " 条不存在（" + ExcerptRules.fileName(ref) + " 共 " + asc.size() + " 条）";
            return r;
        }
        Excerpt target = asc.get(index - 1);
        r.sourceKey = ExcerptRules.sourceKey(target);
        r.entry = target;
        if (delete) {
            if (!store.delete(target.id)) {
                r.error = "删除失败";
                return r;
            }
            r.deleted = true;
            r.remaining = asc.size() - 1;
            r.ok = true;
            return r;
        }
        String newText = target.text == null ? "" : target.text;
        boolean textChanged = false;
        if (text != null && !text.trim().isEmpty()) {
            newText = ExcerptRules.normalize(text);
            textChanged = true;
        } else if (append != null && !append.trim().isEmpty()) {
            newText = ExcerptRules.normalize(newText + append);
            textChanged = true;
        }
        String newNote = target.note == null ? "" : target.note;
        boolean noteChanged = false;
        if (note != null && !note.trim().isEmpty()) {
            newNote = ExcerptRules.normalize(note);
            noteChanged = true;
        }
        if (!textChanged && !noteChanged) {
            r.error = "没有要修改的内容（text / append / note / delete 至少给一个）";
            return r;
        }
        if (textChanged) {
            String problem = ExcerptRules.validate(newText);
            if (!problem.isEmpty()) {
                r.error = "修改后正文不符合要求：" + problem + " 请拆成多条摘抄或缩短后再改。";
                return r;
            }
        }
        target.text = newText;
        target.note = newNote;
        target.updatedAt = System.currentTimeMillis();
        if (!store.update(target)) {
            r.error = "保存失败";
            return r;
        }
        r.remaining = asc.size();
        r.ok = true;
        return r;
    }
}
