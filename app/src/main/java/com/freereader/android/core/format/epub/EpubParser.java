package com.freereader.android.core.format.epub;

import com.freereader.android.core.format.css.CssSheet;
import com.freereader.android.core.format.html.HtmlToIr;
import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.ImageBlock;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.text.EncodingDetect;
import com.freereader.android.core.util.Archives;
import com.freereader.android.core.util.XmlLite;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * EPUB 2 / EPUB 3 可重排解析（纯 Java，JVM 可断言）。
 *
 * 流程：ZIP(OCF) → META-INF/container.xml → OPF → metadata / manifest / spine → 每个 spine XHTML
 * 经 HtmlToIr（XHTML + CSS 子集）变成 IR Section；目录取 EPUB3 nav.xhtml 或 EPUB2 toc.ncx；
 * 图片按引用提取进 Book.resources；DRM/固定版式明确报错（EpubException）。
 *
 * 不依赖扩展名：只要 ZIP 里有 mimetype=application/epub+zip 或 META-INF/container.xml 就按 EPUB 处理。
 */
public final class EpubParser {

    public static final int MAX_XML_BYTES = 8 * 1024 * 1024;
    public static final int MAX_CSS_BYTES = 4 * 1024 * 1024;
    public static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;
    public static final long MAX_TOTAL_RESOURCE_BYTES = 32L * 1024 * 1024;

    /** 解析失败（带错误码，界面/找书用它给出明确提示）。 */
    public static final class EpubException extends Exception {
        public final String code; // NOT_EPUB / CORRUPT / DRM / FIXED_LAYOUT / EMPTY

        public EpubException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private EpubParser() {
    }

    /** 按内容判断是不是 EPUB（不看扩展名）。 */
    public static boolean looksLikeEpub(byte[] data) {
        if (data == null || Archives.detect(data) != Archives.KIND_ZIP) return false;
        Archives.ZipList zl = Archives.listZip(data);
        if (!zl.ok) return false;
        Map<String, Archives.Entry> map = indexEntries(zl.entries);
        Archives.Entry mt = map.get("mimetype");
        if (mt != null) {
            Archives.Extract ex = Archives.extractZipEntry(data, mt, 1024);
            if (ex.ok && ex.data != null) {
                String s = new String(ex.data, StandardCharsets.UTF_8).trim();
                if (s.startsWith("application/epub+zip")) return true;
            }
        }
        return map.containsKey("META-INF/container.xml");
    }

    public static boolean looksLikeEpub(byte[] data, String fileName) {
        String ext = "";
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0) ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        }
        if (ext.equals("epub")) return true;
        return looksLikeEpub(data);
    }

    // ---------- 主入口 ----------

    public static Book parse(byte[] data, String defaultTitle) throws EpubException {
        if (data == null || data.length == 0) throw new EpubException("NOT_EPUB", "文件是空的");
        if (Archives.detect(data) != Archives.KIND_ZIP) {
            throw new EpubException("NOT_EPUB", "不是 EPUB 文件（不是 ZIP 容器）");
        }
        Archives.ZipList zl = Archives.listZip(data);
        if (!zl.ok) {
            throw new EpubException("CORRUPT", "EPUB 容器损坏：" + (zl.detail.isEmpty() ? zl.error : zl.detail));
        }
        Map<String, Archives.Entry> entries = indexEntries(zl.entries);
        Map<String, String> lowerIndex = new HashMap<>();
        for (String k : entries.keySet()) lowerIndex.put(k.toLowerCase(Locale.ROOT), k);

        String fallbackTitle = defaultTitle == null ? "" : defaultTitle.trim();
        Book book = new Book();
        book.format = "EPUB";
        book.title = fallbackTitle;

        // 1) container.xml → OPF 路径
        String opfPath = null;
        Archives.Entry contEntry = entryOf(entries, lowerIndex, "META-INF/container.xml");
        if (contEntry != null) {
            byte[] cb = extract(data, contEntry, 2 * 1024 * 1024, "META-INF/container.xml").data;
            if (cb != null) {
                XmlLite.Node cdoc = XmlLite.parseBytesXml(cb);
                for (XmlLite.Node rf : cdoc.findAll("rootfile")) {
                    String fp = rf.attr("full-path");
                    if (fp != null && !fp.trim().isEmpty()) {
                        opfPath = normPath(decodeHref(fp.trim()));
                        break;
                    }
                }
            }
        }
        if (opfPath == null || entryOf(entries, lowerIndex, opfPath) == null) {
            // 宽松兜底：找任意 .opf（跳过 META-INF）
            String best = null;
            for (String k : entries.keySet()) {
                String low = k.toLowerCase(Locale.ROOT);
                if (low.startsWith("meta-inf/")) continue;
                if (low.endsWith(".opf") && !low.endsWith("/")) {
                    if (best == null || k.length() < best.length()) best = k;
                }
            }
            if (best != null) opfPath = best;
        }
        if (opfPath == null) {
            throw new EpubException("NOT_EPUB", "不是有效的 EPUB（缺少 OPF 内容清单）");
        }
        String opfDir = dirOf(opfPath);

        // 2) 加密检查（字体混淆允许，其余 DRM 拒绝）
        checkEncryption(data, entries, lowerIndex);

        // 3) OPF
        byte[] opfBytes = extract(data, entryOf(entries, lowerIndex, opfPath), MAX_XML_BYTES, opfPath).data;
        if (opfBytes == null) throw new EpubException("CORRUPT", "读不出 OPF 内容清单");
        XmlLite.Node opf = XmlLite.parseBytesXml(opfBytes);
        XmlLite.Node metadata = opf.find("metadata");

        String metaTitle = "";
        List<String> authors = new ArrayList<>();
        String language = "";
        boolean fixedLayout = false;
        if (metadata != null) {
            for (XmlLite.Node t : metadata.findAll("title")) {
                String s = cleanMeta(t.textContent());
                if (!s.isEmpty()) {
                    metaTitle = s;
                    break;
                }
            }
            for (XmlLite.Node c : metadata.findAll("creator")) {
                String s = cleanMeta(c.textContent());
                if (!s.isEmpty()) authors.add(s);
            }
            XmlLite.Node lang = metadata.find("language");
            if (lang != null) language = cleanMeta(lang.textContent());
            for (XmlLite.Node m : metadata.findAll("meta")) {
                String prop = lower(m.attr("property"));
                String name = lower(m.attr("name"));
                String content = lower(m.attr("content"));
                String body = lower(m.textContent().trim());
                if (prop.equals("rendition:layout") && (body.contains("pre-paginated") || content.contains("pre-paginated"))) {
                    fixedLayout = true;
                }
                if (name.equals("fixed-layout") && content.equals("true")) fixedLayout = true;
            }
        }
        if (!fixedLayout) {
            // 兜底：有些书把 rendition:layout 写在畸形 meta 里，直接扫 OPF 原文
            String opfLower = new String(opfBytes, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
            if (opfLower.contains("rendition:layout") && opfLower.contains("pre-paginated")) fixedLayout = true;
        }
        if (!metaTitle.isEmpty()) book.title = metaTitle;
        if (authors.size() == 1) book.author = authors.get(0);
        else if (authors.size() > 1) book.author = join(authors, "、");
        book.language = language;
        if (fixedLayout) {
            throw new EpubException("FIXED_LAYOUT", "这是固定版式 EPUB，当前版本暂不支持（后续版本支持）");
        }

        // 4) manifest / spine
        Map<String, Item> manifest = new LinkedHashMap<>();
        XmlLite.Node manifestNode = opf.find("manifest");
        if (manifestNode != null) {
            for (XmlLite.Node it : manifestNode.children("item")) {
                String id = it.attr("id");
                String href = it.attr("href");
                if (id == null || href == null) continue;
                Item item = new Item();
                item.id = id;
                item.href = decodeHref(href.trim());
                item.path = resolvePath(opfDir, stripFragment(item.href));
                item.mediaType = lower(it.attr("media-type"));
                item.properties = lower(it.attr("properties"));
                manifest.put(id, item);
            }
        }
        XmlLite.Node spineNode = opf.find("spine");
        if (spineNode == null) throw new EpubException("CORRUPT", "EPUB 缺少 spine（阅读顺序）");
        String tocId = spineNode.attr("toc");
        List<Item> spineItems = new ArrayList<>();
        for (XmlLite.Node ref : spineNode.children("itemref")) {
            String idref = ref.attr("idref");
            if (idref == null) continue;
            if ("no".equalsIgnoreCase(ref.attr("linear"))) continue;
            Item item = manifest.get(idref);
            if (item == null) continue;
            spineItems.add(item);
        }
        if (spineItems.isEmpty()) {
            // 所有条目都标了 linear=no 时不强求
            for (XmlLite.Node ref : spineNode.children("itemref")) {
                Item item = manifest.get(ref.attr("idref"));
                if (item != null) spineItems.add(item);
            }
        }
        if (spineItems.isEmpty()) throw new EpubException("CORRUPT", "EPUB 的 spine 里没有可阅读内容");

        // 5) 目录标题（EPUB3 nav 优先，EPUB2 NCX 补齐）
        Map<String, String> tocTitles = new LinkedHashMap<>();
        for (Item it : manifest.values()) {
            if (it.properties.contains("nav")) {
                parseNav(data, entries, lowerIndex, it.path, tocTitles);
            }
        }
        Item ncx = null;
        if (tocId != null) ncx = manifest.get(tocId);
        if (ncx == null) {
            for (Item it : manifest.values()) {
                if (it.mediaType.equals("application/x-dtbncx+xml") || it.path.toLowerCase(Locale.ROOT).endsWith(".ncx")) {
                    ncx = it;
                    break;
                }
            }
        }
        if (ncx != null) parseNcx(data, entries, lowerIndex, ncx.path, tocTitles);

        // 6) 逐 spine 项解析 XHTML
        final long[] resourceBytes = {0L};

        for (Item it : spineItems) {
            if (!isHtmlItem(it)) continue;
            Archives.Entry xe = entryOf(entries, lowerIndex, it.path);
            if (xe == null) continue;
            Archives.Extract ex = Archives.extractZipEntry(data, xe, MAX_XML_BYTES);
            if (!ex.ok || ex.data == null) continue;
            XmlLite.Node doc = XmlLite.parse(ex.data);
            XmlLite.Node body = doc.find("body");
            if (body == null) body = doc;

            CssSheet docCss = new CssSheet();
            parseStyles(doc, dirOf(it.path), docCss, data, entries, lowerIndex);

            final String docPath = it.path;
            HtmlToIr.ImageResolver resolver = new HtmlToIr.ImageResolver() {
                @Override
                public ImageBlock resolve(String src, int attrW, int attrH, String alt) {
                    return resolveImage(data, entries, lowerIndex, book.resources, resourceBytes, docPath,
                            src, attrW, attrH, alt);
                }
            };
            HtmlToIr.Output out = HtmlToIr.convert(body, docCss, resolver);
            if (out.blocks.isEmpty()) continue;

            Section sec = new Section();
            sec.id = "s" + book.sections.size();
            String title = cleanTitle(out.firstHeading);
            if (title.isEmpty()) title = tocTitles.get(it.path);
            if (title == null || title.isEmpty()) title = tocTitles.get(normPath(it.path));
            if (title == null || title.isEmpty()) {
                XmlLite.Node tt = doc.find("title");
                if (tt != null) title = cleanTitle(tt.textContent());
            }
            if (title == null || title.isEmpty()) {
                title = book.title.isEmpty() ? ("第 " + (book.sections.size() + 1) + " 节") : book.title;
            }
            sec.title = title;
            sec.tocEntry = true;
            sec.blocks.addAll(out.blocks);
            sec.finish();
            if (sec.textLength() == 0 && !hasVisualBlock(sec)) continue;
            book.sections.add(sec);
        }

        if (book.sections.isEmpty()) {
            throw new EpubException("EMPTY", "EPUB 里没有可读的正文内容");
        }
        return book;
    }

    /** manifest 只是资源清单；link 和 style 必须在当前 XHTML 内按出现顺序层叠。 */
    private static void parseStyles(XmlLite.Node root, String dir, CssSheet css, byte[] data,
                                    Map<String, Archives.Entry> entries, Map<String, String> lowerIndex) {
        for (XmlLite.Node node : root.children) {
            if (node.isText()) continue;
            if (!"style".equals(node.local) && !"link".equals(node.local)) {
                parseStyles(node, dir, css, data, entries, lowerIndex);
                continue;
            }
            String type = lower(node.attr("type"));
            if (!type.isEmpty() && !type.contains("css")) continue;
            String media = lower(node.attr("media"));
            if (media.contains("print") && !media.contains("screen") && !media.contains("all")) continue;
            if ("style".equals(node.local)) {
                css.parse(node.rawText());
                continue;
            }
            String rel = " " + lower(node.attr("rel")).replaceAll("\\s+", " ") + " ";
            if (!rel.contains(" stylesheet ") || rel.contains(" alternate ") || node.hasAttr("disabled")) continue;
            String href = node.attr("href");
            if (href == null) continue;
            String path = stripFragment(href.trim());
            int query = path.indexOf('?');
            if (query >= 0) path = path.substring(0, query);
            if (path.isEmpty() || path.contains(":") || path.startsWith("//")) continue;
            Archives.Entry e = entryOf(entries, lowerIndex, resolvePath(dir, decodeHref(path)));
            if (e == null) continue;
            Archives.Extract ex = Archives.extractZipEntry(data, e, MAX_CSS_BYTES);
            if (ex.ok && ex.data != null) css.parse(EncodingDetect.decodeText(ex.data));
        }
    }

    // ---------- 加密 / 目录 ----------

    private static void checkEncryption(byte[] data, Map<String, Archives.Entry> entries,
                                        Map<String, String> lowerIndex) throws EpubException {
        Archives.Entry enc = entryOf(entries, lowerIndex, "META-INF/encryption.xml");
        if (enc == null) return;
        Archives.Extract ex = Archives.extractZipEntry(data, enc, 1024 * 1024);
        if (!ex.ok || ex.data == null) return;
        XmlLite.Node doc = XmlLite.parseBytesXml(ex.data);
        for (XmlLite.Node ed : doc.findAll("EncryptedData")) {
            XmlLite.Node em = ed.find("EncryptionMethod");
            String alg = em == null ? "" : lower(em.attr("Algorithm"));
            boolean fontObf = alg.contains("idpf.org/2008/embedding") || alg.contains("ns.adobe.com/pdf/enc#rc");
            if (!fontObf) {
                throw new EpubException("DRM", "这本书有加密保护（DRM），无法打开");
            }
        }
    }

    private static void parseNav(byte[] data, Map<String, Archives.Entry> entries, Map<String, String> lowerIndex,
                                 String navPath, Map<String, String> titles) {
        Archives.Entry e = entryOf(entries, lowerIndex, navPath);
        if (e == null) return;
        Archives.Extract ex = Archives.extractZipEntry(data, e, MAX_XML_BYTES);
        if (!ex.ok || ex.data == null) return;
        XmlLite.Node doc = XmlLite.parse(ex.data);
        List<XmlLite.Node> navs = doc.findAll("nav");
        XmlLite.Node toc = null;
        for (XmlLite.Node n : navs) {
            String type = lower(n.attr("epub:type")) + " " + lower(n.attr("type")) + " " + lower(n.attr("role"));
            if (type.contains("toc") || type.contains("doc-toc")) {
                toc = n;
                break;
            }
        }
        if (toc == null && !navs.isEmpty()) toc = navs.get(0);
        if (toc == null) return;
        String dir = dirOf(navPath);
        for (XmlLite.Node a : toc.findAll("a")) {
            String href = a.attr("href");
            if (href == null) continue;
            String label = cleanTitle(a.textContent());
            if (label.isEmpty()) continue;
            String path = resolvePath(dir, stripFragment(decodeHref(href.trim())));
            if (!path.isEmpty()) titles.putIfAbsent(path, label);
        }
    }

    private static void parseNcx(byte[] data, Map<String, Archives.Entry> entries, Map<String, String> lowerIndex,
                                 String ncxPath, Map<String, String> titles) {
        Archives.Entry e = entryOf(entries, lowerIndex, ncxPath);
        if (e == null) return;
        Archives.Extract ex = Archives.extractZipEntry(data, e, MAX_XML_BYTES);
        if (!ex.ok || ex.data == null) return;
        XmlLite.Node doc = XmlLite.parseBytesXml(ex.data);
        String dir = dirOf(ncxPath);
        for (XmlLite.Node np : doc.findAll("navPoint")) {
            XmlLite.Node label = np.find("navLabel");
            String text = label == null ? "" : cleanTitle(label.textContent());
            XmlLite.Node content = np.find("content");
            String src = content == null ? null : content.attr("src");
            if (text.isEmpty() || src == null) continue;
            String path = resolvePath(dir, stripFragment(decodeHref(src.trim())));
            if (!path.isEmpty()) titles.putIfAbsent(path, text);
        }
    }

    // ---------- 图片 ----------

    private static ImageBlock resolveImage(byte[] data, Map<String, Archives.Entry> entries,
                                           Map<String, String> lowerIndex,
                                           Map<String, byte[]> resources, long[] resourceBytes,
                                           String docPath, String src, int attrW, int attrH, String alt) {
        if (src == null) return null;
        String s = src.trim();
        if (s.isEmpty() || lower(s).startsWith("data:") || lower(s).startsWith("http:") || lower(s).startsWith("https:")) {
            return null;
        }
        String clean = stripFragment(decodeHref(s));
        if (clean.isEmpty()) return null;
        String path = resolvePath(dirOf(docPath), clean);
        String lowPath = path.toLowerCase(Locale.ROOT);
        if (lowPath.endsWith(".svg") || lowPath.endsWith(".xhtml") || lowPath.endsWith(".html")) return null;
        Archives.Entry e = entryOf(entries, lowerIndex, path);
        if (e == null) return null;
        path = normPath(e.name); // 大小写容错命中同一条目时也只计入一次
        byte[] bytes = resources.get(path);
        if (bytes == null) {
            long remaining = MAX_TOTAL_RESOURCE_BYTES - resourceBytes[0];
            if (remaining <= 0 || e.size > remaining) return null;
            Archives.Extract ex = Archives.extractZipEntry(data, e, Math.min(remaining, MAX_IMAGE_BYTES));
            if (!ex.ok || ex.data == null || ex.data.length == 0) return null;
            bytes = ex.data;
            resources.put(path, bytes);
            resourceBytes[0] += bytes.length;
        }
        int w = attrW;
        int h = attrH;
        if (w <= 0 || h <= 0) {
            int[] dims = imageDims(bytes);
            if (dims != null) {
                if (w <= 0) w = dims[0];
                if (h <= 0) h = dims[1];
            }
        }
        ImageBlock ib = new ImageBlock();
        ib.ref = path;
        ib.width = Math.max(0, w);
        ib.height = Math.max(0, h);
        ib.alt = alt == null ? "" : alt;
        return ib;
    }

    /** 从 PNG/JPEG/GIF/BMP 头部读宽高；读不出返回 null。 */
    public static int[] imageDims(byte[] b) {
        if (b == null || b.length < 10) return null;
        // PNG
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G' && b.length >= 24) {
            return new int[]{be32(b, 16), be32(b, 20)};
        }
        // GIF
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            int w = (b[6] & 0xFF) | ((b[7] & 0xFF) << 8);
            int h = (b[8] & 0xFF) | ((b[9] & 0xFF) << 8);
            return new int[]{w, h};
        }
        // BMP
        if (b[0] == 'B' && b[1] == 'M' && b.length >= 26) {
            int w = le32(b, 18);
            int h = Math.abs(le32(b, 22));
            if (w > 0 && h > 0) return new int[]{w, h};
        }
        // JPEG
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            int i = 2;
            while (i + 9 < b.length) {
                if ((b[i] & 0xFF) != 0xFF) {
                    i++;
                    continue;
                }
                int marker = b[i + 1] & 0xFF;
                if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    i += 2;
                    continue;
                }
                if (marker == 0xD9 || marker == 0xDA) break;
                int len = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
                if (len < 2) break;
                // SOF0..SOF3, SOF5..SOF7, SOF9..SOF11, SOF13..SOF15
                if ((marker >= 0xC0 && marker <= 0xC3) || (marker >= 0xC5 && marker <= 0xC7)
                        || (marker >= 0xC9 && marker <= 0xCB) || (marker >= 0xCD && marker <= 0xCF)) {
                    if (i + 9 <= b.length) {
                        int h = ((b[i + 5] & 0xFF) << 8) | (b[i + 6] & 0xFF);
                        int w = ((b[i + 7] & 0xFF) << 8) | (b[i + 8] & 0xFF);
                        if (w > 0 && h > 0) return new int[]{w, h};
                    }
                    break;
                }
                i += 2 + len;
            }
        }
        return null;
    }

    // ---------- 路径/工具 ----------

    private static final class Item {
        String id;
        String href;
        String path;
        String mediaType;
        String properties;
    }

    private static boolean isHtmlItem(Item it) {
        if (it.mediaType.contains("xhtml") || it.mediaType.contains("html") || it.mediaType.equals("application/xml")) {
            return true;
        }
        String p = it.path.toLowerCase(Locale.ROOT);
        return p.endsWith(".xhtml") || p.endsWith(".html") || p.endsWith(".htm");
    }

    private static boolean hasVisualBlock(Section s) {
        for (Block b : s.blocks) {
            if (b instanceof ImageBlock) return true;
            if (b.plainText() != null && !b.plainText().trim().isEmpty()) return true;
            if (b instanceof com.freereader.android.core.ir.Hr) return true;
        }
        return false;
    }

    private static Archives.Extract extract(byte[] data, Archives.Entry e, long max, String name) {
        if (e == null) {
            Archives.Extract r = new Archives.Extract();
            r.error = "NOT_FOUND";
            r.detail = "压缩包内缺少 " + name;
            return r;
        }
        return Archives.extractZipEntry(data, e, max);
    }

    private static Map<String, Archives.Entry> indexEntries(List<Archives.Entry> entries) {
        Map<String, Archives.Entry> map = new HashMap<>();
        for (Archives.Entry e : entries) {
            if (e == null || e.directory) continue;
            String n = normPath(e.name);
            if (!n.isEmpty()) map.put(n, e);
        }
        return map;
    }

    private static Archives.Entry entryOf(Map<String, Archives.Entry> map, Map<String, String> lowerIndex, String path) {
        if (path == null) return null;
        String p = normPath(path);
        Archives.Entry e = map.get(p);
        if (e != null) return e;
        String k = lowerIndex.get(p.toLowerCase(Locale.ROOT));
        return k == null ? null : map.get(k);
    }

    static String normPath(String p) {
        if (p == null) return "";
        String s = p.replace('\\', '/').trim();
        while (s.startsWith("./")) s = s.substring(2);
        while (s.startsWith("/")) s = s.substring(1);
        String[] parts = s.split("/");
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!out.isEmpty()) out.remove(out.size() - 1);
                continue;
            }
            out.add(part);
        }
        return join(out, "/");
    }

    static String dirOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    static String resolvePath(String baseDir, String rel) {
        if (rel == null) return "";
        String r = rel.replace('\\', '/');
        if (r.startsWith("/")) return normPath(r);
        String joined = baseDir == null || baseDir.isEmpty() ? r : baseDir + "/" + r;
        return normPath(joined);
    }

    static String stripFragment(String href) {
        int h = href.indexOf('#');
        return h >= 0 ? href.substring(0, h) : href;
    }

    /** 解码 href 里的 %XX（UTF-8）。 */
    static String decodeHref(String s) {
        if (s == null || s.indexOf('%') < 0) return s == null ? "" : s;
        ByteArrayOutputStream bo = new ByteArrayOutputStream(s.length());
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < raw.length; i++) {
            byte b = raw[i];
            if (b == '%' && i + 2 < raw.length) {
                int hi = hex(raw[i + 1]);
                int lo = hex(raw[i + 2]);
                if (hi >= 0 && lo >= 0) {
                    bo.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            bo.write(b);
        }
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int hex(byte b) {
        if (b >= '0' && b <= '9') return b - '0';
        if (b >= 'a' && b <= 'f') return b - 'a' + 10;
        if (b >= 'A' && b <= 'F') return b - 'A' + 10;
        return -1;
    }

    private static String cleanMeta(String s) {
        if (s == null) return "";
        String t = s.replace('\u00A0', ' ').replaceAll("\\s+", " ").trim();
        return t;
    }

    private static String cleanTitle(String s) {
        String t = cleanMeta(s);
        if (t.length() > 120) t = t.substring(0, 120);
        return t;
    }

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    private static int be32(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 24);
    }
}
