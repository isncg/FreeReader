package com.freereader.android.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.freereader.android.diag.Log;
import com.freereader.android.store.BookFormats;
import com.freereader.android.store.Prefs;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 内置文件浏览器：从任意目录选书（系统 SAF 选择器在这台机上只显示“最近文件”）。
 * - 只列出 BookFormats 支持的类型（TXT 与可自动解压的 ZIP/GZ），过滤掉视频/图片等无关文件
 * - 点文件夹进入、点文件勾选（可跨目录多选）；返回所选文件的绝对路径给 ShelfActivity
 * - API 30+ 需要「所有文件访问权限」（引导去系统设置授权）；API 26-28 申请读存储权限；
 *   API 29 不走这里（ShelfActivity 直接用 SAF，因为 MANAGE_EXTERNAL_STORAGE 在 29 上不存在）
 */
public final class FilePickerActivity extends Activity {

    public static final String EXTRA_PATHS = "paths";
    private static final int REQ_PERM = 11;

    private Prefs prefs;
    private FrameLayout container;
    private View gateView;
    private View browserView;
    private TextView tvPath;
    private TextView tvCount;
    private TextView tvNote;
    private Button btnImport;
    private ListView listView;

    private final List<File> rows = new ArrayList<>();
    private final LinkedHashSet<String> selected = new LinkedHashSet<>();
    private File curDir;
    private BaseAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        container = new FrameLayout(this);
        container.setBackgroundColor(0xFFFFFFFF);
        setContentView(container);
        gateView = buildGate();
        browserView = buildBrowser();
        container.addView(gateView);
        container.addView(browserView);
        if (hasAccess()) {
            showBrowser();
        } else {
            showGate();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (gateView.getVisibility() == View.VISIBLE && hasAccess()) {
            Log.line("picker", "已获得访问权限，进入浏览器");
            showBrowser();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            if (hasAccess()) showBrowser();
            else Toast.makeText(this, "没有存储读取权限，无法浏览文件", Toast.LENGTH_LONG).show();
        }
    }

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        if (Build.VERSION.SDK_INT == 29) return false;
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---------- 授权页 ----------

    private View buildGate() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setGravity(Gravity.CENTER);
        ll.setPadding(dp(28), dp(28), dp(28), dp(28));
        ll.setBackgroundColor(0xFFFFFFFF);

        TextView title = new TextView(this);
        title.setText("需要「所有文件访问权限」");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1A1A1A);
        title.setGravity(Gravity.CENTER);
        ll.addView(title);

        TextView body = new TextView(this);
        body.setText("为了能从手机任意文件夹里选书（系统的文件选择器只显示最近文件），"
                + "需要「所有文件访问权限」。\n\nApp 只读取你选中的书籍文件：不修改、不上传、不扫描其他文件。");
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        body.setTextColor(0xFF555555);
        body.setLineSpacing(dp(4), 1f);
        body.setPadding(0, dp(14), 0, dp(20));
        ll.addView(body);

        Button grant = new Button(this);
        grant.setText("去授权");
        grant.setAllCaps(false);
        grant.setOnClickListener(v -> requestAccess());
        ll.addView(grant, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        Button cancel = new Button(this);
        cancel.setText("返回书架");
        cancel.setAllCaps(false);
        cancel.setOnClickListener(v -> finish());
        ll.addView(cancel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return ll;
    }

    private void requestAccess() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } else {
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_PERM);
            }
        } catch (Throwable t) {
            Log.line("picker", "打开授权页失败 " + Log.stack(t));
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Throwable t2) {
                Toast.makeText(this, "无法打开系统授权页，请到系统设置 → 应用 → FreeReader → 权限 中开启",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    // ---------- 浏览器 ----------

    private View buildBrowser() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(4), dp(6), dp(4), dp(2));
        TextView up = textButton("‹ 上级");
        up.setOnClickListener(v -> goUp());
        top.addView(up);
        tvPath = new TextView(this);
        tvPath.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tvPath.setTextColor(0xFF444444);
        tvPath.setSingleLine(true);
        tvPath.setEllipsize(android.text.TextUtils.TruncateAt.START);
        tvPath.setPadding(dp(4), 0, dp(4), 0);
        top.addView(tvPath, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView roots = textButton("存储");
        roots.setOnClickListener(v -> showRoots());
        top.addView(roots);
        root.addView(top);

        tvNote = new TextView(this);
        tvNote.setText("仅显示 " + BookFormats.acceptedLabel()
                + " 文件（ZIP 会自动解压）；点文件夹进入，点文件勾选（可多选）");
        tvNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvNote.setTextColor(0xFF888888);
        tvNote.setPadding(dp(14), 0, dp(14), dp(6));
        root.addView(tvNote);

        listView = new ListView(this);
        listView.setDivider(new ColorDrawable(0xFFEEEEEE));
        listView.setDividerHeight(1);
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
            public View getView(int pos, View cv, ViewGroup parent) {
                final File f = rows.get(pos);
                LinearLayout row = new LinearLayout(FilePickerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(10), dp(14), dp(10));
                row.setClickable(true);
                row.setBackgroundResource(android.R.drawable.list_selector_background);
                if (f.isDirectory()) {
                    TextView name = new TextView(FilePickerActivity.this);
                    name.setText("▸ " + f.getName() + "/");
                    name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    name.setTextColor(0xFF2F6B4F);
                    name.setSingleLine(true);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    row.setOnClickListener(v -> enterDir(f));
                } else {
                    CheckBox cb = new CheckBox(FilePickerActivity.this);
                    cb.setChecked(selected.contains(f.getAbsolutePath()));
                    cb.setClickable(false);
                    cb.setFocusable(false);
                    row.addView(cb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    TextView name = new TextView(FilePickerActivity.this);
                    name.setText(f.getName());
                    name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    name.setTextColor(0xFF1A1A1A);
                    name.setSingleLine(true);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    TextView size = new TextView(FilePickerActivity.this);
                    size.setText(sizeText(f.length()));
                    size.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                    size.setTextColor(0xFF999999);
                    size.setPadding(dp(8), 0, 0, 0);
                    row.addView(size);
                    row.setOnClickListener(v -> {
                        String p = f.getAbsolutePath();
                        if (!selected.remove(p)) selected.add(p);
                        notifyDataSetChanged();
                        updateCount();
                    });
                }
                return row;
            }
        };
        listView.setAdapter(adapter);
        root.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(dp(14), dp(6), dp(8), dp(6));
        bottom.setBackgroundColor(0xFFF7F7F7);
        tvCount = new TextView(this);
        tvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tvCount.setTextColor(0xFF555555);
        bottom.addView(tvCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnImport = new Button(this);
        btnImport.setAllCaps(false);
        btnImport.setOnClickListener(v -> finishWithSelection());
        bottom.addView(btnImport);
        root.addView(bottom);
        return root;
    }

    private TextView textButton(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTextColor(0xFF2F6B4F);
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        tv.setClickable(true);
        return tv;
    }

    private String sizeText(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    private void showGate() {
        gateView.setVisibility(View.VISIBLE);
        browserView.setVisibility(View.GONE);
    }

    private void showBrowser() {
        gateView.setVisibility(View.GONE);
        browserView.setVisibility(View.VISIBLE);
        File start = null;
        String last = prefs.lastImportDir();
        if (!last.isEmpty()) {
            File f = new File(last);
            if (f.isDirectory() && f.canRead()) start = f;
        }
        if (start == null) {
            File primary = Environment.getExternalStorageDirectory();
            File dl = new File(primary, Environment.DIRECTORY_DOWNLOADS);
            start = dl.isDirectory() ? dl : primary;
        }
        enterDir(start);
    }

    private void enterDir(File dir) {
        if (dir == null || !dir.isDirectory() || !dir.canRead()) {
            Toast.makeText(this, "无法读取该目录", Toast.LENGTH_SHORT).show();
            return;
        }
        curDir = dir;
        prefs.setLastImportDir(dir.getAbsolutePath());
        tvPath.setText(dir.getAbsolutePath());
        rows.clear();
        File[] kids = dir.listFiles();
        List<File> dirs = new ArrayList<>();
        List<File> files = new ArrayList<>();
        if (kids != null) {
            for (File f : kids) {
                String n = f.getName();
                if (n.startsWith(".")) continue;
                if (f.isDirectory()) {
                    if (f.canRead() && f.listFiles() != null) dirs.add(f);
                } else if (f.isFile() && BookFormats.isAcceptedFile(n)) {
                    files.add(f);
                }
            }
        }
        Collections.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        Collections.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        Log.line("picker", "进入 " + dir.getAbsolutePath() + " 目录=" + dirs.size() + " 可导入文件=" + files.size()
                + " 全部子项=" + (kids == null ? -1 : kids.length));
        rows.addAll(dirs);
        rows.addAll(files);
        adapter.notifyDataSetChanged();
        listView.setSelection(0);
        updateCount();
        tvNote.setText(rows.isEmpty()
                ? "此目录没有 " + BookFormats.acceptedLabel() + " 文件（也没有子文件夹）；点「上级」换个位置"
                : "仅显示 " + BookFormats.acceptedLabel() + " 文件（ZIP 会自动解压）；点文件夹进入，点文件勾选（可多选）");
    }

    private void goUp() {
        File primary = Environment.getExternalStorageDirectory();
        if (curDir == null) {
            showRoots();
            return;
        }
        if (curDir.getAbsolutePath().equals(primary.getAbsolutePath())
                || curDir.getParentFile() == null) {
            showRoots();
            return;
        }
        File parent = curDir.getParentFile();
        if (parent != null && parent.canRead() && parent.listFiles() != null) {
            enterDir(parent);
        } else {
            showRoots();
        }
    }

    private void showRoots() {
        final List<File> roots = new ArrayList<>();
        File primary = Environment.getExternalStorageDirectory();
        if (primary != null) roots.add(primary);
        File storage = new File("/storage");
        File[] kids = storage.listFiles();
        if (kids != null) {
            for (File k : kids) {
                String n = k.getName();
                if (n.equals("emulated") || n.equals("self") || n.equals("awd")) continue;
                if (k.isDirectory() && k.canRead() && k.listFiles() != null) roots.add(k);
            }
        }
        if (roots.isEmpty()) {
            Toast.makeText(this, "没有可浏览的存储位置", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] titles = new String[roots.size()];
        for (int i = 0; i < roots.size(); i++) titles[i] = roots.get(i).getAbsolutePath();
        new AlertDialog.Builder(this)
                .setTitle("选择存储位置")
                .setItems(titles, (d, which) -> enterDir(roots.get(which)))
                .show();
    }

    private void updateCount() {
        int n = selected.size();
        tvCount.setText(n == 0 ? "未选择文件" : "已选 " + n + " 个");
        btnImport.setEnabled(n > 0);
        btnImport.setText(n == 0 ? "导入" : "导入 " + n + " 个");
    }

    private void finishWithSelection() {
        if (selected.isEmpty()) return;
        ArrayList<String> out = new ArrayList<>(selected);
        Log.line("picker", "选择 " + out.size() + " 个文件: " + out);
        Intent i = new Intent();
        i.putStringArrayListExtra(EXTRA_PATHS, out);
        setResult(RESULT_OK, i);
        finish();
    }
}
