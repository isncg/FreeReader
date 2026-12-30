package com.freereader.android.finder;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.freereader.android.core.finder.DownloadCheck;
import com.freereader.android.ui.BottomNav;
import com.freereader.android.ui.ReaderActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 下载管理：展示所有下载任务（下载中 / 校验中 / 待确认 / 已加入书架 / 已放弃 / 失败），
 * 在找书页点击链接开始下载后自动打开；每 500ms 刷新一次进度（数据来自 DownloadStore）。
 */
public final class DownloadActivity extends Activity {

    private ListView listView;
    private TextView emptyView;
    private BaseAdapter adapter;
    private final List<DownloadStore.Item> items = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            reload();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.postDelayed(tick, 500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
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
        header.setPadding(dp(4), dp(4), dp(8), dp(2));

        FrameLayout backBtn = new FrameLayout(this);
        backBtn.setClickable(true);
        backBtn.setFocusable(true);
        backBtn.addView(new BottomNav.IconView(this, BottomNav.IconView.BACK, 0xFF333333),
                new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        backBtn.setOnClickListener(v -> finish());
        header.addView(backBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView title = new TextView(this);
        title.setText("下载管理");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1A1A1A);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMargins(dp(4), 0, dp(4), 0);
        header.addView(title, tlp);

        TextView clear = new TextView(this);
        clear.setText("清空已结束");
        clear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clear.setTextColor(0xFF2F6B4F);
        clear.setPadding(dp(10), dp(8), dp(10), dp(8));
        clear.setOnClickListener(v -> confirmClear());
        header.addView(clear);
        root.addView(header);

        FrameLayout fl = new FrameLayout(this);
        fl.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        listView = new ListView(this);
        listView.setDivider(new ColorDrawable(0xFFE6E6E6));
        listView.setDividerHeight(1);
        fl.addView(listView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(this);
        emptyView.setText("还没有下载记录。\n在「找书」页点击候选链接开始下载后会自动显示在这里。");
        emptyView.setTextColor(0xFF888888);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(32), dp(24), dp(32), dp(24));
        fl.addView(emptyView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(fl);

        adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return items.size();
            }

            @Override
            public Object getItem(int pos) {
                return items.get(pos);
            }

            @Override
            public long getItemId(int pos) {
                return pos;
            }

            @Override
            public View getView(int pos, View cv, ViewGroup parent) {
                Row r;
                if (cv instanceof Row) {
                    r = (Row) cv;
                } else {
                    r = new Row();
                }
                r.bind(items.get(pos));
                return r;
            }
        };
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, pos, id) -> onItemTap(items.get(pos)));
        return root;
    }

    private void reload() {
        List<DownloadStore.Item> fresh = DownloadStore.list(this);
        boolean changed = fresh.size() != items.size();
        if (!changed) {
            for (int i = 0; i < fresh.size(); i++) {
                DownloadStore.Item a = fresh.get(i), b = items.get(i);
                if (!a.id.equals(b.id) || !a.state.equals(b.state) || !a.message.equals(b.message)
                        || a.bytes != b.bytes || a.total != b.total || !a.title.equals(b.title)) {
                    changed = true;
                    break;
                }
            }
        }
        if (changed) {
            items.clear();
            items.addAll(fresh);
            adapter.notifyDataSetChanged();
        }
        emptyView.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void onItemTap(DownloadStore.Item it) {
        if (DownloadStore.ST_IMPORTED.equals(it.state) && !it.bookId.isEmpty()) {
            try {
                Intent i = new Intent(this, ReaderActivity.class);
                i.putExtra(ReaderActivity.EXTRA_BOOK_ID, it.bookId);
                startActivity(i);
            } catch (Throwable t) {
                Toast.makeText(this, "打开失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (DownloadStore.ST_CHECKED.equals(it.state)) {
            // 回到找书页处理确认（加入书架 / 选择压缩包条目）
            finish();
            return;
        }
        if (DownloadStore.ST_FAILED.equals(it.state)) {
            retryItem(it);
            return;
        }
        if (DownloadStore.ST_PAUSED.equals(it.state)) {
            resumeItem(it);
            return;
        }
        if (DownloadStore.ST_DOWNLOADING.equals(it.state) || DownloadStore.ST_VERIFYING.equals(it.state)) {
            Toast.makeText(this, "正在进行中，完成后会更新状态", Toast.LENGTH_SHORT).show();
        } else if (it.message != null && !it.message.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle(it.title.isEmpty() ? "下载记录" : "《" + it.title + "》")
                    .setMessage(it.message)
                    .setPositiveButton("知道了", null)
                    .show();
        }
    }

    private void retryItem(DownloadStore.Item it) {
        String err = FinderActivity.retryFailed(it.id);
        if (err == null || err.isEmpty()) {
            Toast.makeText(this, "正在继续下载《" + it.title + "》…", Toast.LENGTH_SHORT).show();
            reload();
        } else {
            new AlertDialog.Builder(this)
                    .setTitle("无法继续下载")
                    .setMessage(err)
                    .setPositiveButton("知道了", null)
                    .show();
        }
    }

    private void pauseItem(DownloadStore.Item it) {
        DownloadJobs.requestPause(it.id);
        Toast.makeText(this, "正在暂停…", Toast.LENGTH_SHORT).show();
    }

    private void resumeItem(DownloadStore.Item it) {
        String err = FinderActivity.resumePaused(it.id);
        if (err == null || err.isEmpty()) {
            Toast.makeText(this, "正在继续下载《" + it.title + "》…", Toast.LENGTH_SHORT).show();
            reload();
        } else {
            new AlertDialog.Builder(this)
                    .setTitle("无法继续下载")
                    .setMessage(err)
                    .setPositiveButton("知道了", null)
                    .show();
        }
    }

    private void confirmDelete(final DownloadStore.Item it) {
        boolean active = DownloadStore.ST_DOWNLOADING.equals(it.state)
                || DownloadStore.ST_VERIFYING.equals(it.state)
                || DownloadStore.ST_PAUSED.equals(it.state);
        String extra;
        if (DownloadStore.ST_IMPORTED.equals(it.state)) {
            extra = "只删除下载记录，书架里的书不会删除。";
        } else if (active) {
            extra = "进行中的下载会被取消，未入库的文件不会保存。";
        } else {
            extra = "未入库的文件不会保存。";
        }
        new AlertDialog.Builder(this)
                .setTitle("删除下载任务")
                .setMessage("删除《" + it.title + "》的下载任务？\n" + extra)
                .setPositiveButton("删除", (d, w) -> {
                    FinderActivity.deleteTask(DownloadActivity.this, it);
                    Toast.makeText(this, "已删除任务", Toast.LENGTH_SHORT).show();
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空下载记录")
                .setMessage("清除已入库、已放弃、失败和待确认的记录。待确认文件将丢弃；下载中、暂停和校验中的任务保留。")
                .setPositiveButton("清空", (d, w) -> {
                    FinderActivity.clearFinished(this);
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static String stateLabel(String state) {
        switch (state) {
            case DownloadStore.ST_DOWNLOADING:
                return "下载中";
            case DownloadStore.ST_PAUSED:
                return "已暂停";
            case DownloadStore.ST_VERIFYING:
                return "校验中";
            case DownloadStore.ST_CHECKED:
                return "待确认";
            case DownloadStore.ST_IMPORTED:
                return "已加入书架";
            case DownloadStore.ST_DISCARDED:
                return "已放弃";
            case DownloadStore.ST_FAILED:
                return "失败";
            default:
                return state;
        }
    }

    private static int stateColor(String state) {
        switch (state) {
            case DownloadStore.ST_IMPORTED:
                return 0xFF2F6B4F;
            case DownloadStore.ST_FAILED:
                return 0xFFB3261E;
            case DownloadStore.ST_PAUSED:
                return 0xFFB26A00;
            case DownloadStore.ST_CHECKED:
                return 0xFFB26A00;
            case DownloadStore.ST_DISCARDED:
                return 0xFF888888;
            default:
                return 0xFF2F6B4F;
        }
    }

    /** 一行下载记录（复用视图，避免轮询刷新时反复 new）。 */
    private final class Row extends LinearLayout {
        final TextView title;
        final TextView state;
        final ProgressBar bar;
        final TextView sub;
        final TextView msg;
        final TextView btnMain;
        final TextView btnDelete;
        DownloadStore.Item bound;
        final SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());

        Row() {
            super(DownloadActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(16), dp(10), dp(16), dp(10));

            LinearLayout top = new LinearLayout(DownloadActivity.this);
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            title = new TextView(DownloadActivity.this);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            title.setTextColor(0xFF1A1A1A);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            state = new TextView(DownloadActivity.this);
            state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            state.setPadding(dp(8), 0, 0, 0);
            top.addView(state);
            addView(top);

            bar = new ProgressBar(DownloadActivity.this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
            blp.topMargin = dp(6);
            addView(bar, blp);

            sub = new TextView(DownloadActivity.this);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            sub.setTextColor(0xFF777777);
            sub.setPadding(0, dp(5), 0, 0);
            addView(sub);

            msg = new TextView(DownloadActivity.this);
            msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            msg.setTextColor(0xFF555555);
            msg.setPadding(0, dp(3), 0, 0);
            msg.setMaxLines(4);
            msg.setEllipsize(android.text.TextUtils.TruncateAt.END);
            addView(msg);

            LinearLayout actions = new LinearLayout(DownloadActivity.this);
            actions.setOrientation(HORIZONTAL);
            actions.setGravity(Gravity.END);
            actions.setPadding(0, dp(4), 0, 0);
            btnMain = actionButton();
            btnDelete = actionButton();
            actions.addView(btnMain);
            actions.addView(btnDelete);
            addView(actions);
            btnMain.setOnClickListener(v -> {
                DownloadStore.Item it = bound;
                if (it == null) return;
                if (DownloadStore.ST_PAUSED.equals(it.state)) resumeItem(it);
                else if (DownloadStore.ST_FAILED.equals(it.state)) retryItem(it);
                else if (DownloadStore.ST_DOWNLOADING.equals(it.state)) pauseItem(it);
            });
            btnDelete.setOnClickListener(v -> {
                DownloadStore.Item it = bound;
                if (it != null) confirmDelete(it);
            });
        }

        TextView actionButton() {
            TextView tv = new TextView(DownloadActivity.this);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setTextColor(0xFF2F6B4F);
            tv.setPadding(dp(12), dp(5), dp(12), dp(5));
            tv.setClickable(true);
            tv.setFocusable(true);
            return tv;
        }

        void bind(DownloadStore.Item it) {
            bound = it;
            title.setText(it.title == null || it.title.isEmpty() ? "未命名" : it.title);
            state.setText(stateLabel(it.state));
            state.setTextColor(stateColor(it.state));

            boolean downloading = DownloadStore.ST_DOWNLOADING.equals(it.state);
            boolean paused = DownloadStore.ST_PAUSED.equals(it.state);
            boolean failed = DownloadStore.ST_FAILED.equals(it.state);
            boolean canRetry = (failed || paused) && DownloadJobs.retry(it.id) != null;
            bar.setVisibility(downloading || paused ? View.VISIBLE : View.GONE);
            if (downloading || paused) {
                if (it.total > 0) {
                    bar.setIndeterminate(false);
                    bar.setProgress((int) Math.min(100, it.bytes * 100 / it.total));
                } else {
                    bar.setIndeterminate(downloading);
                    if (paused) bar.setProgress(0);
                }
            }
            if (downloading) {
                btnMain.setVisibility(View.VISIBLE);
                btnMain.setText("暂停");
            } else if (paused && canRetry) {
                btnMain.setVisibility(View.VISIBLE);
                btnMain.setText("继续");
            } else if (failed && canRetry) {
                btnMain.setVisibility(View.VISIBLE);
                btnMain.setText("重试");
            } else {
                btnMain.setVisibility(View.GONE);
            }
            btnDelete.setVisibility(View.VISIBLE);
            btnDelete.setText(DownloadStore.ST_IMPORTED.equals(it.state) ? "删除记录" : "删除");

            StringBuilder sb = new StringBuilder();
            if (it.bytes > 0 || downloading || paused) {
                sb.append(DownloadCheck.fmtBytes((int) Math.min(Integer.MAX_VALUE, it.bytes)));
                if (it.total > 0) {
                    sb.append(" / ").append(DownloadCheck.fmtBytes((int) Math.min(Integer.MAX_VALUE, it.total)));
                    sb.append("（").append(Math.min(100, it.bytes * 100 / it.total)).append("%）");
                }
            }
            if (it.host != null && !it.host.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(it.host);
            }
            long t = it.updatedAt > 0 ? it.updatedAt : it.startedAt;
            if (t > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(fmt.format(new Date(t)));
            }
            sub.setText(sb.toString());
            sub.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);

            String m = it.message == null ? "" : it.message.trim();
            if (DownloadStore.ST_CHECKED.equals(it.state) && m.isEmpty()) m = "下载完成，点此回到找书页确认加入书架";
            if ((failed || paused) && !canRetry) {
                m = DownloadJobs.NO_RETRY + (m.isEmpty() ? "" : "\n" + m);
            } else if (paused && m.isEmpty()) {
                m = "已暂停，点继续下载接着下";
            } else if (failed) {
                m = (m.isEmpty() ? "" : m + "\n") + "点此重试下载";
            }
            if (DownloadStore.ST_IMPORTED.equals(it.state) && it.bookId != null && !it.bookId.isEmpty()) {
                if (!m.isEmpty()) m = m + "\n（点此打开阅读）";
            }
            msg.setText(m);
            msg.setVisibility(m.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }
}
