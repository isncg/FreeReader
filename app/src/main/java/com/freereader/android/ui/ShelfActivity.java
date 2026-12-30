package com.freereader.android.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.freereader.android.core.format.epub.EpubParser;
import com.freereader.android.core.shelf.Grouping;
import com.freereader.android.core.util.Archives;
import com.freereader.android.diag.Log;
import com.freereader.android.diag.SampleDump;
import com.freereader.android.store.BookExporter;
import com.freereader.android.store.BookFileProvider;
import com.freereader.android.store.BookFiles;
import com.freereader.android.store.BookFormats;
import com.freereader.android.store.BookImporter;
import com.freereader.android.store.LibraryStore;
import com.freereader.android.store.Prefs;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 书架：导入 TXT / EPUB / ZIP（自动解压提取）、列表、删除；首次打开自动生成排版样张（无 adb 时用于验证排版）。 */
public final class ShelfActivity extends Activity {

    private static final int REQ_IMPORT = 1; // SAF 兜底（仅 API 29）
    private static final int REQ_PICK = 2;   // 内置文件浏览器

    private LibraryStore store;
    private Prefs prefs;
    private ExecutorService worker;
    private ListView listView;
    private TextView emptyView;
    private final List<Grouping.Row> rows = new ArrayList<>();
    private final Map<String, LibraryStore.BookRecord> bookById = new HashMap<>();
    private final Set<Long> collapsed = new HashSet<>();
    private boolean booksEmpty = true;
    private BaseAdapter adapter;
    private volatile boolean sampleRunning = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new LibraryStore(this);
        prefs = new Prefs(this);
        collapsed.addAll(Grouping.parseIds(prefs.shelfCollapsed()));
        worker = Executors.newSingleThreadExecutor();
        setContentView(buildUi());
        reload();
        if (prefs.sampleDone() < SampleDump.SAMPLE_VERSION) {
            runSample();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdownNow();
        store.close();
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
        header.setPadding(dp(16), dp(10), dp(8), dp(6));
        TextView title = new TextView(this);
        title.setText("FreeReader");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1A1A1A);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 导入：图标按钮（书本 + 加号）；样张按钮已移到设置页
        FrameLayout importBtn = new FrameLayout(this);
        importBtn.setClickable(true);
        importBtn.setFocusable(true);
        importBtn.setContentDescription("导入");
        importBtn.addView(new BottomNav.IconView(this, BottomNav.IconView.IMPORT, 0xFF2F6B4F),
                new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        importBtn.setOnClickListener(v -> startImport());
        header.addView(importBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(header);

        FrameLayout fl = new FrameLayout(this);
        fl.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        listView = new ListView(this);
        listView.setDivider(new ColorDrawable(0xFFE6E6E6));
        listView.setDividerHeight(1);
        fl.addView(listView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(this);
        emptyView.setText("书架还是空的。\n点右上角「导入」选择 TXT / EPUB / MD / PDF 文件，或点下方「找书」在线查找。\n（FB2、MOBI 等格式在后续版本支持）");
        emptyView.setTextColor(0xFF888888);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(32), dp(24), dp(32), dp(24));
        emptyView.setVisibility(View.GONE);
        fl.addView(emptyView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(fl);

        adapter = new BaseAdapter() {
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
                return pos;
            }

            @Override
            public int getViewTypeCount() {
                return 2;
            }

            @Override
            public int getItemViewType(int pos) {
                return rows.get(pos).type;
            }

            @Override
            public View getView(int pos, View cv, ViewGroup parent) {
                Grouping.Row row = rows.get(pos);
                if (row.type == Grouping.ROW_GROUP) {
                    TextView h;
                    if (cv instanceof TextView) {
                        h = (TextView) cv;
                    } else {
                        h = new TextView(ShelfActivity.this);
                        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                        h.setTypeface(Typeface.DEFAULT_BOLD);
                        h.setTextColor(0xFF2F4B3A);
                        h.setBackgroundColor(0xFFEDF2EE);
                        h.setPadding(dp(16), dp(11), dp(16), dp(11));
                    }
                    String label = (row.collapsed ? "▸ " : "▾ ") + row.group.name
                            + (row.memberCount > 0 ? "  ·  " + row.memberCount + " 本" : "  ·  空分组");
                    h.setText(label);
                    return h;
                }
                LinearLayout ll;
                if (cv instanceof LinearLayout) {
                    ll = (LinearLayout) cv;
                } else {
                    ll = new LinearLayout(ShelfActivity.this);
                    ll.setOrientation(LinearLayout.VERTICAL);
                    TextView t = new TextView(ShelfActivity.this);
                    t.setId(android.R.id.text1);
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
                    t.setTextColor(0xFF1A1A1A);
                    ll.addView(t);
                    TextView s = new TextView(ShelfActivity.this);
                    s.setId(android.R.id.text2);
                    s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                    s.setTextColor(0xFF777777);
                    s.setPadding(0, dp(3), 0, 0);
                    ll.addView(s);
                }
                ll.setPadding(row.group != null ? dp(30) : dp(16), dp(12), dp(16), dp(12));
                LibraryStore.BookRecord r = bookById.get(row.book.id);
                TextView t = ll.findViewById(android.R.id.text1);
                TextView s = ll.findViewById(android.R.id.text2);
                if (r == null) {
                    t.setText(row.book.title);
                    s.setText("");
                    return ll;
                }
                t.setText(r.title);
                String sub = (r.author == null || r.author.isEmpty() ? "未知作者" : r.author)
                        + " · " + r.format + " · "
                        + (r.percent > 0.05f ? String.format(Locale.US, "已读 %.0f%%", r.percent) : "未读");
                s.setText(sub);
                return ll;
            }
        };
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, pos, id) -> {
            Grouping.Row row = rows.get(pos);
            if (row.type == Grouping.ROW_GROUP) {
                toggleGroup(row.group.id);
                return;
            }
            LibraryStore.BookRecord r = bookById.get(row.book.id);
            if (r == null) return;
            Intent i = new Intent(ShelfActivity.this, ReaderActivity.class);
            i.putExtra(ReaderActivity.EXTRA_BOOK_ID, r.id);
            startActivity(i);
        });
        listView.setOnItemLongClickListener((parent, view, pos, id) -> {
            Grouping.Row row = rows.get(pos);
            if (row.type == Grouping.ROW_GROUP) {
                showGroupMenu(row.group);
            } else {
                LibraryStore.BookRecord r = bookById.get(row.book.id);
                if (r != null) showBookMenu(r);
            }
            return true;
        });

        // 底部主菜单：书架 / 找书 / 设置
        root.addView(BottomNav.create(this, BottomNav.TAB_SHELF),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    private void reload() {
        try {
            List<LibraryStore.BookRecord> books = store.listBooks();
            List<LibraryStore.GroupRecord> groups = store.listGroups();
            bookById.clear();
            List<Grouping.Book> gbooks = new ArrayList<>();
            for (LibraryStore.BookRecord r : books) {
                bookById.put(r.id, r);
                long st = Math.max(r.lastReadAt, r.addedAt);
                gbooks.add(new Grouping.Book(r.id, r.title, r.groupId, st));
            }
            List<Grouping.Group> ggroups = new ArrayList<>();
            for (LibraryStore.GroupRecord g : groups) {
                ggroups.add(new Grouping.Group(g.id, g.name, g.createdAt));
            }
            List<Grouping.Row> out = Grouping.layout(gbooks, ggroups, collapsed);
            rows.clear();
            rows.addAll(out);
            booksEmpty = books.isEmpty();
        } catch (Throwable t) {
            Log.line("shelf", "读取书架失败 " + Log.stack(t));
        }
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(booksEmpty ? View.VISIBLE : View.GONE);
    }

    private void toggleGroup(long groupId) {
        if (!collapsed.remove(groupId)) collapsed.add(groupId);
        prefs.setShelfCollapsed(Grouping.joinIds(collapsed));
        reload();
    }

    /** 长按书籍弹出菜单：重命名 / 加入分组 / 导出 / 分享 / 删除。 */
    private void showBookMenu(final LibraryStore.BookRecord r) {
        final String[] actions = {"重命名", "加入分组…", "导出到「下载」", "分享给好友…", "删除"};
        new AlertDialog.Builder(this)
                .setTitle("《" + r.title + "》")
                .setItems(actions, (d, which) -> {
                    if (which == 0) showRenameDialog(r);
                    else if (which == 1) showAssignGroupDialog(r);
                    else if (which == 2) exportBook(r);
                    else if (which == 3) shareBook(r);
                    else confirmDelete(r);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 把书导出到公共目录「下载/FreeReader/导出/<书名>.<ext>」（大 PDF 在后台线程流式拷贝）。 */
    private void exportBook(final LibraryStore.BookRecord r) {
        Toast.makeText(this, "正在导出《" + r.title + "》…", Toast.LENGTH_SHORT).show();
        final android.content.Context appCtx = getApplicationContext();
        new Thread(() -> {
            try {
                long n = BookExporter.exportToDownload(appCtx, r);
                final String path = new File(BookExporter.exportDirPath(), BookExporter.displayName(r)).getAbsolutePath();
                Log.line("shelf", "导出 《" + r.title + "》 → " + path + " bytes=" + n);
                runOnUiThread(() -> Toast.makeText(this, "已导出到：\n" + path, Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                Log.line("shelf", "导出失败 《" + r.title + "》 " + Log.stack(t));
                final String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                runOnUiThread(() -> Toast.makeText(this, "导出失败：" + msg, Toast.LENGTH_LONG).show());
            }
        }, "export-book").start();
    }

    /** 通过系统分享把书籍文件发给其它 App（微信好友等）：content:// 只读 URI + 临时读权限。 */
    private void shareBook(final LibraryStore.BookRecord r) {
        File f = new File(r.path == null ? "" : r.path);
        if (!f.isFile()) {
            Toast.makeText(this, "书籍文件不存在，无法分享", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String name = BookExporter.displayName(r);
            Uri uri = BookFileProvider.uriFor(r.id, name);
            String mime = BookExporter.mimeOf(BookExporter.extOf(r));
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, r.title);
            send.putExtra(Intent.EXTRA_TITLE, name);
            send.setClipData(android.content.ClipData.newUri(getContentResolver(), name, uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Log.line("shelf", "分享 《" + r.title + "》 uri=" + uri + " mime=" + mime);
            startActivity(Intent.createChooser(send, "分享《" + r.title + "》"));
        } catch (Throwable t) {
            Log.line("shelf", "分享失败 《" + r.title + "》 " + Log.stack(t));
            Toast.makeText(this, "分享失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private interface OnGroupCreated {
        void onGroup(long id);
    }

    /** 选一个已有分组 / 新建分组 / 移出分组。 */
    private void showAssignGroupDialog(final LibraryStore.BookRecord r) {
        final List<LibraryStore.GroupRecord> groups = store.listGroups();
        final List<String> labels = new ArrayList<>();
        for (LibraryStore.GroupRecord g : groups) {
            String cur = g.id == r.groupId ? "（当前）" : "";
            labels.add(g.name + cur);
        }
        final int idxNew = labels.size();
        labels.add("＋ 新建分组…");
        final int idxOut = labels.size();
        if (r.groupId != 0) labels.add("移出分组");
        new AlertDialog.Builder(this)
                .setTitle("《" + r.title + "》加入分组")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which < groups.size()) {
                        assignBookGroup(r, groups.get(which).id);
                    } else if (which == idxNew) {
                        showNewGroupDialog(Grouping.suggestGroupName(r.title), id -> assignBookGroup(r, id));
                    } else if (which == idxOut) {
                        assignBookGroup(r, 0);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void assignBookGroup(final LibraryStore.BookRecord r, final long groupId) {
        try {
            store.setBookGroup(r.id, groupId);
            Log.line("shelf", "分组 《" + r.title + "》 id=" + r.id + " → groupId=" + groupId);
        } catch (Throwable t) {
            Log.line("shelf", "分组失败 " + Log.stack(t));
        }
        reload();
    }

    private void showNewGroupDialog(final String prefill, final OnGroupCreated cb) {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setText(prefill == null ? "" : prefill);
        e.setSelection(e.getText().length());
        int pad = dp(16);
        e.setPadding(pad, dp(8), pad, dp(8));
        new AlertDialog.Builder(this)
                .setTitle("新建分组")
                .setView(e)
                .setPositiveButton("创建", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty()) {
                        Toast.makeText(this, "分组名不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        long id = store.createGroup(n);
                        if (id <= 0) {
                            Toast.makeText(this, "创建分组失败", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Log.line("shelf", "新建分组 id=" + id + " 「" + n + "」");
                        if (cb != null) cb.onGroup(id);
                        else reload();
                    } catch (Throwable t) {
                        Log.line("shelf", "新建分组失败 " + Log.stack(t));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 长按分组头：重命名 / 管理书籍 / 删除。 */
    private void showGroupMenu(final Grouping.Group g) {
        final String[] actions = {"重命名分组", "管理书籍…", "删除分组"};
        new AlertDialog.Builder(this)
                .setTitle("分组「" + g.name + "」")
                .setItems(actions, (d, which) -> {
                    if (which == 0) showRenameGroupDialog(g);
                    else if (which == 1) showGroupMembersDialog(g);
                    else confirmDeleteGroup(g);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showRenameGroupDialog(final Grouping.Group g) {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setText(g.name);
        e.setSelection(e.getText().length());
        int pad = dp(16);
        e.setPadding(pad, dp(8), pad, dp(8));
        new AlertDialog.Builder(this)
                .setTitle("重命名分组")
                .setView(e)
                .setPositiveButton("保存", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty()) {
                        Toast.makeText(this, "分组名不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        store.renameGroup(g.id, n);
                        Log.line("shelf", "重命名分组 id=" + g.id + " 「" + g.name + "」→「" + n + "」");
                    } catch (Throwable t) {
                        Log.line("shelf", "重命名分组失败 " + Log.stack(t));
                    }
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 勾选式批量设置分组成员（轻小说各卷一次全选进来）。 */
    private void showGroupMembersDialog(final Grouping.Group g) {
        final List<LibraryStore.BookRecord> books = store.listBooks();
        if (books.isEmpty()) {
            Toast.makeText(this, "书架还没有书", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] names = new String[books.size()];
        final boolean[] checked = new boolean[books.size()];
        for (int i = 0; i < books.size(); i++) {
            LibraryStore.BookRecord r = books.get(i);
            names[i] = r.title;
            checked[i] = r.groupId == g.id;
        }
        new AlertDialog.Builder(this)
                .setTitle("「" + g.name + "」里有哪些书")
                .setMultiChoiceItems(names, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("保存", (d, w) -> {
                    List<String> ids = new ArrayList<>();
                    for (int i = 0; i < books.size(); i++) {
                        if (checked[i]) ids.add(books.get(i).id);
                    }
                    try {
                        store.applyGroupMembership(g.id, ids);
                        Log.line("shelf", "分组「" + g.name + "」成员=" + ids.size());
                    } catch (Throwable t) {
                        Log.line("shelf", "保存分组成员失败 " + Log.stack(t));
                    }
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteGroup(final Grouping.Group g) {
        new AlertDialog.Builder(this)
                .setTitle("删除分组")
                .setMessage("删除分组「" + g.name + "」？\n（组里的书不会被删除，只是回到未分组）")
                .setPositiveButton("删除", (d, w) -> {
                    try {
                        store.deleteGroup(g.id);
                        collapsed.remove(g.id);
                        prefs.setShelfCollapsed(Grouping.joinIds(collapsed));
                        Log.line("shelf", "删除分组 id=" + g.id + " 「" + g.name + "」");
                    } catch (Throwable t) {
                        Log.line("shelf", "删除分组失败 " + Log.stack(t));
                    }
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showRenameDialog(final LibraryStore.BookRecord r) {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setText(r.title);
        e.setSelection(e.getText().length());
        int pad = dp(16);
        e.setPadding(pad, dp(8), pad, dp(8));
        new AlertDialog.Builder(this)
                .setTitle("重命名")
                .setView(e)
                .setPositiveButton("保存", (d, w) -> {
                    String t = e.getText().toString().trim();
                    if (t.isEmpty()) {
                        Toast.makeText(this, "书名不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (t.length() > 120) t = t.substring(0, 120);
                    try {
                        store.renameBook(r.id, t);
                        Log.line("shelf", "重命名 id=" + r.id + " 《" + r.title + "》→《" + t + "》");
                    } catch (Throwable th) {
                        Log.line("shelf", "重命名失败 " + Log.stack(th));
                    }
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDelete(LibraryStore.BookRecord r) {
        new AlertDialog.Builder(this)
                .setTitle("删除书籍")
                .setMessage("从书架删除《" + r.title + "》？\n（只删 App 私有目录里的副本，不动原始文件）")
                .setPositiveButton("删除", (d, w) -> {
                    try {
                        store.deleteBook(r.id);
                        BookFiles.deleteBookDir(this, r.id);
                        Log.line("shelf", "删除 " + r.title + " id=" + r.id);
                    } catch (Throwable t) {
                        Log.line("shelf", "删除失败 " + Log.stack(t));
                    }
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startImport() {
        // API 29 没有 MANAGE_EXTERNAL_STORAGE，scoped storage 下 File API 读不了 txt → 用系统选择器兜底
        if (Build.VERSION.SDK_INT == 29) {
            startSafImport();
            return;
        }
        // 其余版本走内置文件浏览器：可浏览任意目录 + 只列支持的类型
        try {
            startActivityForResult(new Intent(this, FilePickerActivity.class), REQ_PICK);
        } catch (Throwable t) {
            Log.line("import", "内置选择器打不开，回退 SAF " + Log.stack(t));
            startSafImport();
        }
    }

    private void startSafImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/plain", "application/epub+zip", "application/pdf", "text/markdown", "application/zip", "application/gzip"});
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PICK) {
            ArrayList<String> paths = data.getStringArrayListExtra(FilePickerActivity.EXTRA_PATHS);
            Log.line("import", "收到选择 count=" + (paths == null ? 0 : paths.size()));
            if (paths == null || paths.isEmpty()) return;
            Toast.makeText(this, "正在导入 " + paths.size() + " 个文件…", Toast.LENGTH_SHORT).show();
            worker.execute(() -> importPaths(paths));
            return;
        }
        if (requestCode == REQ_IMPORT) {
            final List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                for (int i = 0; i < n; i++) uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (uris.isEmpty()) return;
            Toast.makeText(this, "正在导入 " + uris.size() + " 个文件…", Toast.LENGTH_SHORT).show();
            worker.execute(() -> importFiles(uris));
        }
    }

    private static final class ImportOutcome {
        int ok;
        int skip;
        int fail;
        final StringBuilder detail = new StringBuilder();
    }

    /** 一次从压缩包里最多导入多少个 TXT（合集 zip 里有几十本时避免把书架灌满）。 */
    private static final int MAX_ARCHIVE_IMPORTS = 20;

    private void importPaths(List<String> paths) {
        ImportOutcome out = new ImportOutcome();
        Log.line("import", "开始导入 " + paths.size() + " 个");
        for (String p : paths) {
            File f = new File(p);
            String name = f.getName();
            try {
                if (!BookFormats.isAcceptedFile(name)) {
                    out.skip++;
                    out.detail.append("不支持的类型：").append(name).append("\n");
                    Log.line("import", "跳过不支持的类型 " + name + " ext=" + BookFormats.ext(name));
                    continue;
                }
                // PDF 走流式拷贝（不把整份读进内存），上限放宽到 MAX_PDF_BYTES（512MB）
                if ("pdf".equals(BookFormats.ext(name))) {
                    long len = f.length();
                    if (len > BookFiles.MAX_PDF_BYTES) {
                        out.fail++;
                        out.detail.append("文件太大（>").append(BookFiles.MAX_PDF_BYTES / (1024 * 1024))
                                .append("MB）：").append(name).append("\n");
                        Log.line("import", "PDF 太大 " + name + " bytes=" + len + " 上限=" + BookFiles.MAX_PDF_BYTES);
                        continue;
                    }
                    Log.line("import", "PDF 流式导入开始 " + name + " bytes=" + len);
                    countImport(out, name, BookImporter.importPdfFile(this, store, f, name, null));
                    continue;
                }
                if (f.length() > BookFiles.MAX_IMPORT_BYTES) {
                    out.fail++;
                    out.detail.append("文件太大（>64MB）：").append(name).append("\n");
                    Log.line("import", "文件太大 " + name + " bytes=" + f.length() + " 上限=" + BookFiles.MAX_IMPORT_BYTES);
                    continue;
                }
                Log.line("import", "读取 " + name + " bytes=" + f.length() + " ext=" + BookFormats.ext(name));
                importOne(BookFiles.readFile(f), name, out);
            } catch (Throwable t) {
                out.fail++;
                out.detail.append("失败：").append(name).append("（").append(t.getMessage()).append("）\n");
                Log.line("import", "失败 " + name + " " + Log.stack(t));
            }
        }
        finishImport(out);
    }

    /** 兼容 API 29 的系统选择器路径（Uri 来源）。 */
    private void importFiles(List<Uri> uris) {
        ImportOutcome out = new ImportOutcome();
        for (Uri uri : uris) {
            String name = BookFiles.displayName(this, uri);
            try {
                String ext = BookFormats.ext(name);
                if (!ext.isEmpty() && !BookFormats.isAcceptedExt(ext)) {
                    out.skip++;
                    out.detail.append("不支持的类型：").append(name).append("\n");
                    Log.line("import", "跳过不支持的类型 " + name);
                    continue;
                }
                if ("pdf".equals(ext) || (ext.isEmpty() && "application/pdf".equals(getContentResolver().getType(uri)))) {
                    countImport(out, name, BookImporter.importPdfUri(this, store, uri, name));
                } else {
                    importOne(BookFiles.readAll(this, uri), name, out);
                }
            } catch (Throwable t) {
                out.fail++;
                out.detail.append("失败：").append(name).append("（").append(t.getMessage()).append("）\n");
                Log.line("import", "失败 " + name + " " + Log.stack(t));
            }
        }
        finishImport(out);
    }

    private void importOne(byte[] data, String name, ImportOutcome out) {
        // EPUB 也是 ZIP 容器，必须在压缩包分流之前识别（按扩展名或内容里的 mimetype/container.xml）
        if (BookFormats.isSupportedExt(BookFormats.ext(name)) && "epub".equals(BookFormats.ext(name))
                || EpubParser.looksLikeEpub(data)) {
            importTxtData(data, name, out);
            return;
        }
        int kind = Archives.detect(data);
        if (kind == Archives.KIND_ZIP || kind == Archives.KIND_GZIP) {
            importArchive(data, name, out, kind);
            return;
        }
        if (Archives.isUnsupportedArchive(kind)) {
            out.fail++;
            out.detail.append("解压失败：").append(name).append("（")
                    .append(Archives.kindLabel(kind)).append(" 压缩包暂不支持解压）\n");
            return;
        }
        if (BookFormats.isArchiveExt(BookFormats.ext(name))) {
            out.fail++;
            out.detail.append("解压失败：").append(name).append("（不是有效的压缩包或已损坏）\n");
            Log.line("import", "压缩包识别失败 " + name);
            return;
        }
        importTxtData(data, name, out);
    }

    /** 压缩包：按魔数解压（扩展名可能是 .bin；ZIP 解出全部 TXT 候选，每个成为一本书）。 */
    private void importArchive(byte[] data, String name, ImportOutcome out, int kind) {
        if (kind == Archives.KIND_GZIP) {
            Archives.Extract ex = Archives.extractGzip(data, name, BookFiles.MAX_IMPORT_BYTES);
            if (!ex.ok) {
                out.fail++;
                out.detail.append("解压失败：").append(name).append("（").append(ex.detail).append("）\n");
                return;
            }
            String entryName = ex.name == null || ex.name.isEmpty() ? name : ex.name;
            out.detail.append("从压缩包提取：").append(name).append(" → ").append(entryName).append("\n");
            Log.line("import", "解压 gzip " + name + " → " + entryName + " bytes=" + ex.data.length);
            importTxtData(ex.data, entryName, out);
            return;
        }
        Archives.ZipList zl = Archives.listZip(data);
        if (!zl.ok) {
            out.fail++;
            out.detail.append("解压失败：").append(name).append("（").append(zl.detail).append("）\n");
            Log.line("import", "解压 zip 失败 " + name + " " + zl.error + " " + zl.detail);
            return;
        }
        List<Archives.Entry> cands = Archives.bookCandidates(zl.entries, BookFormats.SUPPORTED_EXT);
        if (cands.isEmpty()) {
            out.fail++;
            String why = Archives.hasEncrypted(zl.entries) ? "压缩包有密码保护"
                    : "里面没有 " + BookFormats.supportedLabel() + "（" + Archives.describeNames(zl.entries, 4) + "）";
            out.detail.append("解压失败：").append(name).append("（").append(why).append("）\n");
            Log.line("import", "解压 zip 无可用条目 " + name + " entries=" + zl.entries.size()
                    + " encrypted=" + Archives.hasEncrypted(zl.entries));
            return;
        }
        int n = Math.min(cands.size(), MAX_ARCHIVE_IMPORTS);
        for (int i = 0; i < n; i++) {
            Archives.Entry e = cands.get(i);
            String entryName = Archives.entryBase(e.name);
            Archives.Extract ex = Archives.extractZipEntry(data, e, BookFiles.MAX_IMPORT_BYTES);
            if (!ex.ok) {
                out.fail++;
                out.detail.append("解压失败：").append(name).append(" → ").append(entryName)
                        .append("（").append(ex.detail).append("）\n");
                Log.line("import", "解压 zip 条目失败 " + name + " → " + entryName + " " + ex.error + " " + ex.detail);
                continue;
            }
            out.detail.append("从压缩包提取：").append(name).append(" → ").append(entryName).append("\n");
            Log.line("import", "解压 zip " + name + " → " + entryName + " bytes=" + ex.data.length
                    + " / zip=" + data.length + " entries=" + zl.entries.size() + " 候选=" + cands.size());
            importTxtData(ex.data, entryName, out);
        }
        if (cands.size() > n) {
            out.skip++;
            out.detail.append("跳过：").append(name).append(" 内还有 ").append(cands.size() - n)
                    .append(" 个 ").append(BookFormats.supportedLabel()).append(" 未导入（一次最多 ")
                    .append(MAX_ARCHIVE_IMPORTS).append(" 个）\n");
        }
    }

    /** 解析并入库一本（自动识别 TXT / EPUB）。 */
    private void importTxtData(byte[] data, String name, ImportOutcome out) {
        countImport(out, name, BookImporter.importBook(this, store, data, name));
    }

    /** 把一次导入结果写日志并计入统计（TXT/EPUB/PDF 共用）。 */
    private void countImport(ImportOutcome out, String name, BookImporter.Result r) {
        Log.line("import", "结果 " + name + " status=" + r.status + " format=" + r.format + " sections=" + r.sections
                + " msg=" + (r.message == null ? "" : r.message));
        if (r.status == BookImporter.OK) {
            out.ok++;
            out.detail.append("已导入：").append(r.title)
                    .append(r.format == null || r.format.isEmpty() ? "" : "（" + r.format + "）")
                    .append("（").append(r.sections).append(" 节）\n");
        } else if (r.status == BookImporter.SKIP) {
            out.skip++;
            out.detail.append("已在书架：").append(r.title).append("\n");
        } else {
            out.fail++;
            out.detail.append("失败：").append(name).append("（").append(r.message).append("）\n");
        }
    }

    private void finishImport(ImportOutcome out) {
        final String summary = "导入完成：成功 " + out.ok + "，跳过 " + out.skip + "，失败 " + out.fail
                + (out.detail.length() > 0 ? "\n" + out.detail : "");
        runOnUiThread(() -> {
            Toast.makeText(this, summary, Toast.LENGTH_LONG).show();
            reload();
        });
    }

    private void runSample() {
        if (sampleRunning) return;
        sampleRunning = true;
        Toast.makeText(this, "正在生成排版样张…", Toast.LENGTH_SHORT).show();
        worker.execute(() -> {
            try {
                String rel = SampleDump.run(this);
                prefs.setSampleDone(SampleDump.SAMPLE_VERSION);
                runOnUiThread(() -> Toast.makeText(this, "样张已写入 下载/" + rel, Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                Log.line("sample", "样张生成失败 " + Log.stack(t));
                runOnUiThread(() -> Toast.makeText(this, "样张生成失败（详情见 下载/FreeReaderLog.txt）",
                        Toast.LENGTH_LONG).show());
            } finally {
                sampleRunning = false;
            }
        });
    }
}
