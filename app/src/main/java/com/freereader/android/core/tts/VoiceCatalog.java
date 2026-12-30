package com.freereader.android.core.tts;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 音色（模型）目录的状态逻辑（纯 Java，JVM 可断言）：
 * 已下载/未下载、启用/使用中（当前生效模型 = Prefs 里记的 id 且文件完整），
 * 以及「当前生效模型」的选择规则（偏好命中且已下载就用它，否则取目录里第一个已下载的）。
 */
public final class VoiceCatalog {

    /** 目录里一条音色的展示行。 */
    public static final class Row {
        public final TtsCatalog.Entry entry;
        public final boolean downloaded;
        public final boolean active;

        Row(TtsCatalog.Entry entry, boolean downloaded, boolean active) {
            this.entry = entry;
            this.downloaded = downloaded;
            this.active = active;
        }

        public String label() {
            return entry.name + (entry.recommended ? "（推荐）" : "");
        }

        public String stateLabel() {
            if (active) return "使用中";
            return downloaded ? "已下载" : "未下载";
        }
    }

    private VoiceCatalog() {
    }

    /** 目录顺序 → 每条的下载/启用状态；只有 activeId 对应的已下载条目算「使用中」。 */
    public static List<Row> rows(Collection<String> downloadedIds, String activeId) {
        Set<String> have = new HashSet<>();
        if (downloadedIds != null) have.addAll(downloadedIds);
        String active = activeId == null ? "" : activeId.trim();
        List<Row> out = new ArrayList<>();
        for (TtsCatalog.Entry e : TtsCatalog.all()) {
            boolean down = have.contains(e.id);
            out.add(new Row(e, down, down && e.id.equals(active)));
        }
        return out;
    }

    /**
     * 实际要用的模型 id：偏好 id 已下载就用它；否则取目录顺序里第一个已下载的；一个都没有返回空串。
     */
    public static String effectiveModel(String prefId, Collection<String> downloadedIds) {
        Set<String> have = new HashSet<>();
        if (downloadedIds != null) have.addAll(downloadedIds);
        String pref = prefId == null ? "" : prefId.trim();
        if (!pref.isEmpty() && have.contains(pref)) return pref;
        for (TtsCatalog.Entry e : TtsCatalog.all()) {
            if (have.contains(e.id)) return e.id;
        }
        return "";
    }

    /** 启用状态：该条目已下载且就是当前生效模型。 */
    public static boolean enabled(TtsCatalog.Entry e, String activeId, boolean downloaded) {
        return e != null && downloaded && e.id.equals(activeId == null ? "" : activeId.trim());
    }

    /** 下载状态列文案（已下载优先于下载中/失败记录）。 */
    public static String downloadStatus(boolean downloaded, int state, long got, long total, long expected) {
        if (downloaded) return TtsCatalog.downloadStatusText(TtsCatalog.ST_DOWNLOADED, expected, expected, expected);
        return TtsCatalog.downloadStatusText(state, got, total, expected);
    }
}
