package com.freereader.android.core.finder;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 找书对话历史的持久化（纯 Java，只用 java.io，JVM 可测）：每个会话一个 chats/<id>.json，
 * 另有 chats/index.json 保存 id/标题/时间/轮数供列表用（避免为了列历史读取全部正文）。
 * 一个会话存：AI 总结并会随对话更新的标题、模型消息历史（含 tool_calls / reasoning，可接着聊）、
 * 消息列表行（含候选，重新打开还能点下载）。
 */
public final class ChatStore {

    /** 会话快照。list() 只填元数据字段；load() 填全。 */
    public static final class Session {
        public String id = "";
        public String title = "";
        public long createdAt;
        public long updatedAt;
        public int turns;
        public final List<AiClient.Message> messages = new ArrayList<>();
        public final List<AgentTranscript.Row> rows = new ArrayList<>();
    }

    public static final int MAX_SESSIONS = 30;
    public static final int MAX_TITLE_CHARS = 16;

    private final File dir;
    private final File indexFile;

    public ChatStore(File dir) {
        this.dir = dir;
        this.indexFile = new File(dir, "index.json");
    }

    public File dir() {
        return dir;
    }

    /** 会话列表（只填元数据），按最近更新倒序。 */
    public List<Session> list() {
        List<Session> out = new ArrayList<>();
        for (Object o : readIndex()) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Session s = new Session();
            s.id = Json.firstString(m, "id");
            s.title = Json.firstString(m, "title");
            s.createdAt = (long) num(m.get("createdAt"));
            s.updatedAt = (long) num(m.get("updatedAt"));
            s.turns = (int) num(m.get("turns"));
            if (!s.id.isEmpty()) out.add(s);
        }
        Collections.sort(out, new Comparator<Session>() {
            @Override
            public int compare(Session a, Session b) {
                return Long.compare(b.updatedAt, a.updatedAt);
            }
        });
        return out;
    }

    /** 读一个完整会话（消息历史 + 消息列表行）；不存在或损坏返回 null。 */
    public Session load(String id) {
        if (id == null || id.isEmpty()) return null;
        File f = file(id);
        if (!f.isFile()) return null;
        try {
            Object root = Json.parse(readText(f));
            if (!(root instanceof Map)) return null;
            Map<?, ?> m = (Map<?, ?>) root;
            Session s = new Session();
            s.id = Json.firstString(m, "id");
            if (s.id.isEmpty()) s.id = id;
            s.title = Json.firstString(m, "title");
            s.createdAt = (long) num(m.get("createdAt"));
            s.updatedAt = (long) num(m.get("updatedAt"));
            s.turns = (int) num(m.get("turns"));
            for (Object o : Json.select(m, "messages[]")) {
                if (o instanceof Map) s.messages.add(messageFrom((Map<?, ?>) o));
            }
            for (Object o : Json.select(m, "rows[]")) {
                if (o instanceof Map) {
                    AgentTranscript.Row r = rowFrom((Map<?, ?>) o);
                    if (r != null) s.rows.add(r);
                }
            }
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 写入会话并更新索引；超过 MAX_SESSIONS 时删掉最旧的会话文件。 */
    public boolean save(Session s) {
        if (s == null || s.id == null || s.id.isEmpty()) return false;
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
            if (s.createdAt <= 0) s.createdAt = System.currentTimeMillis();
            if (s.updatedAt <= 0) s.updatedAt = System.currentTimeMillis();
            ensureImages(s); // 图片 data URL 落成侧文件（img/<chatId>/n.jpg），消息里只记文件名
            writeText(file(s.id), JsonOut.write(sessionToMap(s)) + "\n");

            List<Map<String, Object>> idx = new ArrayList<>();
            boolean replaced = false;
            for (Object o : readIndex()) {
                if (!(o instanceof Map)) continue;
                Map<?, ?> em = (Map<?, ?>) o;
                String eid = Json.firstString(em, "id");
                if (eid.isEmpty()) continue;
                if (eid.equals(s.id)) {
                    idx.add(metaMap(s));
                    replaced = true;
                } else {
                    Map<String, Object> keep = new LinkedHashMap<>();
                    keep.put("id", eid);
                    keep.put("title", Json.firstString(em, "title"));
                    keep.put("createdAt", (long) num(em.get("createdAt")));
                    keep.put("updatedAt", (long) num(em.get("updatedAt")));
                    keep.put("turns", (int) num(em.get("turns")));
                    idx.add(keep);
                }
            }
            if (!replaced) idx.add(metaMap(s));
            Collections.sort(idx, new Comparator<Map<String, Object>>() {
                @Override
                public int compare(Map<String, Object> a, Map<String, Object> b) {
                    return Double.compare(((Number) b.get("updatedAt")).doubleValue(),
                            ((Number) a.get("updatedAt")).doubleValue());
                }
            });
            while (idx.size() > MAX_SESSIONS) {
                Map<String, Object> drop = idx.remove(idx.size() - 1);
                String did = String.valueOf(drop.get("id"));
                if (!did.equals(s.id)) {
                    //noinspection ResultOfMethodCallIgnored
                    file(did).delete();
                }
            }
            writeText(indexFile, JsonOut.write(idx) + "\n");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 删除一个会话（文件和索引项）以及它存的图片。 */
    public void delete(String id) {
        if (id == null || id.isEmpty()) return;
        //noinspection ResultOfMethodCallIgnored
        file(id).delete();
        deleteRecursive(new File(new File(dir, "img"), safeId(id)));
        List<Map<String, Object>> idx = new ArrayList<>();
        for (Object o : readIndex()) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> em = (Map<?, ?>) o;
            String eid = Json.firstString(em, "id");
            if (eid.isEmpty() || eid.equals(id)) continue;
            Map<String, Object> keep = new LinkedHashMap<>();
            keep.put("id", eid);
            keep.put("title", Json.firstString(em, "title"));
            keep.put("createdAt", (long) num(em.get("createdAt")));
            keep.put("updatedAt", (long) num(em.get("updatedAt")));
            keep.put("turns", (int) num(em.get("turns")));
            idx.add(keep);
        }
        try {
            if (!dir.isDirectory()) dir.mkdirs();
            writeText(indexFile, JsonOut.write(idx) + "\n");
        } catch (Throwable ignored) {
        }
    }

    /** 生成一个不重复的会话 id（毫秒时间戳）。 */
    public String newId() {
        long t = System.currentTimeMillis();
        String id = Long.toString(t);
        while (file(id).exists()) {
            t++;
            id = Long.toString(t);
        }
        return id;
    }

    // ---------- 序列化 ----------

    private File file(String id) {
        return new File(dir, safeId(id) + ".json");
    }

    /** id 只允许字母数字和 - _，挡住路径穿越。 */
    public static String safeId(String id) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < (id == null ? 0 : id.length()); i++) {
            char c = id.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '-' || c == '_') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "invalid" : sb.toString();
    }

    private static Map<String, Object> metaMap(Session s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id);
        m.put("title", s.title == null ? "" : s.title);
        m.put("createdAt", s.createdAt);
        m.put("updatedAt", s.updatedAt);
        m.put("turns", s.turns);
        return m;
    }

    static Map<String, Object> sessionToMap(Session s) {
        Map<String, Object> m = metaMap(s);
        List<Object> msgs = new ArrayList<>();
        for (AiClient.Message msg : s.messages) msgs.add(messageToMap(msg));
        m.put("messages", msgs);
        List<Object> rows = new ArrayList<>();
        for (AgentTranscript.Row r : s.rows) rows.add(rowToMap(r));
        m.put("rows", rows);
        return m;
    }

    static Map<String, Object> messageToMap(AiClient.Message msg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", msg.role == null ? "" : msg.role);
        m.put("content", msg.content == null ? "" : msg.content);
        if (msg.internal) m.put("internal", true);
        if (!msg.images.isEmpty()) m.put("images", msg.images.size()); // 只记张数：base64 不进历史文件
        if (!msg.imageFiles.isEmpty()) {
            List<Object> arr = new ArrayList<>();
            for (String n : msg.imageFiles) if (n != null && !n.isEmpty()) arr.add(n);
            if (!arr.isEmpty()) m.put("image_files", arr); // 侧存文件名：历史图片可以再 image_search
        }
        if (msg.reasoning != null && !msg.reasoning.isEmpty()) m.put("reasoning", msg.reasoning);
        if (msg.toolCallId != null && !msg.toolCallId.isEmpty()) m.put("tool_call_id", msg.toolCallId);
        if (msg.toolName != null && !msg.toolName.isEmpty()) m.put("tool_name", msg.toolName);
        if (!msg.toolCalls.isEmpty()) {
            List<Object> arr = new ArrayList<>();
            for (AiClient.ToolCall tc : msg.toolCalls) {
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("id", tc.id == null ? "" : tc.id);
                tm.put("name", tc.name == null ? "" : tc.name);
                tm.put("arguments", tc.arguments == null ? "{}" : tc.arguments);
                arr.add(tm);
            }
            m.put("tool_calls", arr);
        }
        return m;
    }

    static AiClient.Message messageFrom(Map<?, ?> m) {
        AiClient.Message msg = new AiClient.Message();
        String role = Json.firstString(m, "role");
        msg.role = role.isEmpty() ? "user" : role;
        msg.content = Json.firstString(m, "content");
        msg.internal = "true".equals(Json.firstString(m, "internal"));
        msg.reasoning = Json.firstString(m, "reasoning");
        msg.toolCallId = Json.firstString(m, "tool_call_id");
        msg.toolName = Json.firstString(m, "tool_name");
        for (Object o : Json.select(m, "image_files[]")) {
            String n = Json.text(o);
            if (!n.isEmpty()) msg.imageFiles.add(n);
        }
        for (Object o : Json.select(m, "tool_calls[]")) {
            if (!(o instanceof Map)) continue;
            AiClient.ToolCall tc = new AiClient.ToolCall();
            tc.id = Json.firstString(o, "id");
            tc.name = Json.firstString(o, "name");
            String args = Json.firstString(o, "arguments");
            tc.arguments = args.isEmpty() ? "{}" : args;
            if (!tc.name.isEmpty() || !tc.id.isEmpty()) msg.toolCalls.add(tc);
        }
        return msg;
    }

    private static Map<String, Object> rowToMap(AgentTranscript.Row r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id);
        m.put("kind", r.kind);
        m.put("step", r.step);
        m.put("group", r.group);
        if (r.title != null && !r.title.isEmpty()) m.put("title", r.title);
        if (r.text != null && !r.text.isEmpty()) m.put("text", r.text);
        if (r.toolName != null && !r.toolName.isEmpty()) m.put("tool", r.toolName);
        if (r.args != null && !r.args.isEmpty()) m.put("args", r.args);
        if (r.result != null && !r.result.isEmpty()) m.put("result", r.result);
        m.put("state", r.state);
        if (r.expanded) m.put("expanded", true);
        if (r.userToggled) m.put("toggled", true);
        if (r.current) m.put("current", true);
        if (!r.candidates.isEmpty()) {
            List<Object> arr = new ArrayList<>();
            for (Candidate c : r.candidates) {
                Map<String, Object> cm = new LinkedHashMap<>();
                cm.put("title", c.title == null ? "" : c.title);
                cm.put("author", c.author == null ? "" : c.author);
                cm.put("format", c.format == null ? "" : c.format);
                cm.put("url", c.downloadUrl == null ? "" : c.downloadUrl);
                if (c.needsLogin) cm.put("needsLogin", true);
                cm.put("sourceName", c.sourceName == null ? "" : c.sourceName);
                arr.add(cm);
            }
            m.put("candidates", arr);
        }
        return m;
    }

    private static AgentTranscript.Row rowFrom(Map<?, ?> m) {
        AgentTranscript.Row r = new AgentTranscript.Row();
        r.id = (int) num(m.get("id"));
        r.kind = (int) num(m.get("kind"));
        r.step = (int) num(m.get("step"));
        r.group = (int) num(m.get("group"));
        r.title = Json.firstString(m, "title");
        r.text = Json.firstString(m, "text");
        r.toolName = Json.firstString(m, "tool");
        r.args = Json.firstString(m, "args");
        r.result = Json.firstString(m, "result");
        r.state = (int) num(m.get("state"));
        r.expanded = "true".equals(Json.firstString(m, "expanded"));
        r.userToggled = "true".equals(Json.firstString(m, "toggled"));
        r.current = "true".equals(Json.firstString(m, "current"));
        if (r.kind <= 0) return null;
        for (Object o : Json.select(m, "candidates[]")) {
            if (!(o instanceof Map)) continue;
            Candidate c = new Candidate();
            c.title = Json.firstString(o, "title");
            c.author = Json.firstString(o, "author");
            c.format = Json.firstString(o, "format");
            c.downloadUrl = Json.firstString(o, "url");
            c.pageUrl = c.downloadUrl;
            c.needsLogin = "true".equals(Json.firstString(o, "needsLogin"));
            c.sourceName = Json.firstString(o, "sourceName");
            c.sourceId = "ai";
            r.candidates.add(c);
        }
        return r;
    }

    /** 把消息里还没落盘的 data URL 图片写到 img/<chatId>/n.jpg，并给消息填 imageFiles 引用。 */
    private void ensureImages(Session s) {
        int maxSeq = 0;
        for (AiClient.Message m : s.messages) {
            for (String n : m.imageFiles) {
                String num = n.replaceAll("[^0-9].*$", "");
                try {
                    maxSeq = Math.max(maxSeq, Integer.parseInt(num));
                } catch (Throwable ignored) {
                }
            }
        }
        File imgDir = new File(new File(dir, "img"), safeId(s.id));
        for (AiClient.Message m : s.messages) {
            if (m.images.isEmpty()) continue;
            if (m.imageFiles.size() == m.images.size()) continue; // 已有映射
            m.imageFiles.clear();
            if (!imgDir.isDirectory()) imgDir.mkdirs();
            for (String dataUrl : m.images) {
                if (dataUrl == null || dataUrl.isEmpty()) continue;
                String name = (++maxSeq) + ".jpg";
                File f = new File(imgDir, name);
                if (!f.isFile()) writeImageFile(dataUrl, f);
                m.imageFiles.add(name);
            }
        }
    }

    private static void writeImageFile(String dataUrl, File f) {
        try {
            int comma = dataUrl.indexOf(',');
            String b64 = comma >= 0 ? dataUrl.substring(comma + 1) : dataUrl;
            byte[] b = java.util.Base64.getDecoder().decode(b64.replaceAll("\\s+", ""));
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(b);
            } finally {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读会话侧存的图片，转回 data URL（找历史图片用）；找不到/损坏返回 ""。 */
    public String imageDataUrl(String chatId, String imageFile) {
        if (chatId == null || chatId.isEmpty() || imageFile == null || imageFile.isEmpty()) return "";
        if (imageFile.indexOf('/') >= 0 || imageFile.indexOf('\\') >= 0 || imageFile.contains("..")) return "";
        File f = new File(new File(new File(dir, "img"), safeId(chatId)), imageFile);
        if (!f.isFile()) return "";
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            String mime = imageFile.toLowerCase(java.util.Locale.ROOT).endsWith(".png") ? "image/png" : "image/jpeg";
            return "data:" + mime + ";base64," + java.util.Base64.getEncoder().encodeToString(bos.toByteArray());
        } catch (Throwable t) {
            return "";
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) deleteRecursive(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ---------- 小工具 ----------

    private List<Object> readIndex() {
        if (!indexFile.isFile()) return new ArrayList<>();
        try {
            Object root = Json.parse(readText(indexFile));
            return root instanceof List ? new ArrayList<>((List<?>) root) : new ArrayList<>();
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    private static double num(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static String readText(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    static void writeText(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } finally {
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
        if (!tmp.renameTo(f)) {
            // 某些文件系统不能覆盖改名：退化为直接写
            FileOutputStream out2 = new FileOutputStream(f);
            try {
                out2.write(text.getBytes(StandardCharsets.UTF_8));
            } finally {
                try {
                    out2.close();
                } catch (IOException ignored) {
                }
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }
}
