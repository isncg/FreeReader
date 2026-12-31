package com.freereader.android.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.finder.ChatGptAccount;
import com.freereader.android.store.Prefs;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/** 登录只交给外部浏览器；切到后台等待授权时保留回环监听。 */
final class ChatGptSettings extends LinearLayout {
    private final Activity activity;
    private final Prefs prefs;
    private final ExecutorService worker;
    private final ChatGptAccount account;
    private final TextView identity, message;
    private final Button login, model, test, logout;
    private ChatGptAccount.Authorization pending;
    private List<ChatGptAccount.Registration> saved = java.util.Collections.emptyList();
    private int epoch;

    ChatGptSettings(Activity activity, Prefs prefs, ExecutorService worker) {
        super(activity);
        this.activity = activity;
        this.prefs = prefs;
        this.worker = worker;
        account = ChatGptAccount.get(activity);
        setOrientation(VERTICAL);
        TextView tip = new TextView(activity);
        tip.setTextSize(13);
        tip.setTextColor(0xFF555555);
        tip.setText("使用 ChatGPT 订阅额度（预览），不自动改用 API Key。找书会向 OpenAI 发送对话、所附图片、网页摘要及核验用的文件开头。\n登录在系统浏览器完成。应用内连接跟随系统代理，本机回调需直连 127.0.0.1。");
        addView(tip);
        identity = new TextView(activity);
        identity.setTextSize(14);
        identity.setTextColor(0xFF2F6B4F);
        addView(identity);
        login = button(this, "Continue with ChatGPT", v -> {
            if (pending != null) cancel("已取消登录");
            else if (saved.isEmpty()) authorize(null);
            else chooseAccount();
        });
        model = button(this, "模型：自动选择", v -> selectModel());
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(HORIZONTAL);
        addView(actions);
        test = button(actions, "测试连接", v -> ping());
        button(actions, "管理用量", v -> open(ChatGptAccount.USAGE_URL));
        logout = button(actions, "退出登录", v -> new AlertDialog.Builder(activity)
                .setTitle("退出 ChatGPT？")
                .setMessage("会尝试撤销连接并清除本机令牌。保留账号标识供下次登录，可在登录时选择忘记。不会切换到 API Key。")
                .setNegativeButton("取消", null).setPositiveButton("退出登录", (d, w) -> disconnect()).show());
        message = new TextView(activity);
        message.setTextColor(0xFF555555);
        message.setTextSize(13);
        addView(message);
    }

    private Button button(LinearLayout row, String label, OnClickListener listener) {
        Button button = new Button(activity);
        button.setAllCaps(false);
        button.setTextSize(13);
        button.setText(label);
        button.setOnClickListener(listener);
        row.addView(button, row == this ? new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                : new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        return button;
    }

    void activate(boolean active) {
        setVisibility(active ? VISIBLE : GONE);
        if (active) refresh("");
        else cancel("");
    }

    void setForeground(boolean active) {
        if (pending == null) return;
        pending.setForeground(active);
        if (active) message.setText("正在等待或验证浏览器授权，请保持 FreeReader 在前台…");
    }

    void cancel(String reason) {
        ++epoch;
        if (pending != null) pending.cancel();
        pending = null;
        if (!reason.isEmpty()) refresh(reason);
    }

    private int begin(String progress) {
        message.setText(progress);
        login.setEnabled(false);
        model.setEnabled(false);
        test.setEnabled(false);
        logout.setEnabled(false);
        return ++epoch;
    }

    private boolean valid(int token) {
        return token == epoch && !activity.isFinishing() && !activity.isDestroyed() && getVisibility() == VISIBLE;
    }

    private void refresh(String result) {
        int token = begin(result);
        worker.execute(() -> {
            ChatGptAccount.Status status = account.status();
            activity.runOnUiThread(() -> {
                if (!valid(token)) return;
                identity.setText(status.label);
                saved = status.saved;
                login.setEnabled(true);
                login.setVisibility(status.enabled ? GONE : VISIBLE);
                login.setText(status.signedIn ? "重新授权 ChatGPT" : "Continue with ChatGPT");
                logout.setVisibility(status.signedIn ? VISIBLE : GONE);
                logout.setEnabled(status.signedIn);
                model.setVisibility(status.enabled ? VISIBLE : GONE);
                model.setEnabled(status.enabled);
                model.setText("模型：" + (prefs.chatGptModel().isEmpty() ? "自动选择" : prefs.chatGptModel()) + "  ▾");
                test.setEnabled(status.enabled);
                if (status.enabled && prefs.firstChatGptUse(status.registrationId)) {
                    new AlertDialog.Builder(activity).setTitle("正在使用 ChatGPT 订阅")
                            .setMessage("找书、生成对话标题和核验下载内容会使用你的 ChatGPT 额度。可随时在「管理用量」中查看和调整限制。")
                            .setPositiveButton("知道了", null).show();
                }
            });
        });
    }

    private void open(String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (RuntimeException e) {
            if (pending != null) cancel("无法启动系统浏览器，请检查浏览器设置");
            else message.setText("无法启动系统浏览器");
        }
    }

    private void chooseAccount() {
        String[] labels = new String[saved.size() + 1];
        for (int i = 0; i < saved.size(); i++) labels[i] = saved.get(i).label;
        labels[saved.size()] = "添加其他 ChatGPT 账号";
        new AlertDialog.Builder(activity).setTitle("选择已注册账号")
                .setItems(labels, (d, i) -> authorize(i == saved.size() ? null : saved.get(i)))
                .setNegativeButton("取消", null)
                .setNeutralButton("忘记全部账号", (d, i) -> {
                    int token = begin("正在清理…");
                    worker.execute(() -> {
                        String result = account.forget();
                        activity.runOnUiThread(() -> { if (valid(token)) refresh(result); });
                    });
                }).show();
    }

    private void authorize(ChatGptAccount.Registration registration) {
        int token = begin("正在准备授权…");
        ChatGptAccount.Authorization auth = account.new Authorization();
        pending = auth;
        login.setText("取消登录");
        login.setEnabled(true);
        worker.execute(() -> {
            String result = auth.run(registration, url -> activity.runOnUiThread(() -> {
                if (!valid(token)) { auth.cancel(); return; }
                message.setText("请在浏览器中确认授权，完成后返回 FreeReader。");
                open(url);
            }));
            activity.runOnUiThread(() -> {
                if (!valid(token)) return;
                pending = null;
                refresh(result);
            });
        });
    }

    private void selectModel() {
        int token = begin("正在获取当前账号的可用模型…");
        worker.execute(() -> {
            try {
                Map<String, String> names = account.models();
                List<String> ids = new ArrayList<>(names.keySet());
                activity.runOnUiThread(() -> {
                    if (!valid(token)) return;
                    String[] labels = new String[ids.size() + 1];
                    labels[0] = "自动选择（" + names.get(ids.get(0)) + "）";
                    for (int i = 0; i < ids.size(); i++) labels[i + 1] = names.get(ids.get(i));
                    int index = ids.indexOf(prefs.chatGptModel());
                    int selected = prefs.chatGptModel().isEmpty() ? 0 : index < 0 ? -1 : index + 1;
                    new AlertDialog.Builder(activity).setTitle("订阅可用模型")
                            .setSingleChoiceItems(labels, selected, (d, which) -> {
                                prefs.setChatGptModel(which == 0 ? "" : ids.get(which - 1));
                                d.dismiss();
                            }).setNegativeButton("取消", null).setOnDismissListener(d -> {
                                if (valid(token)) refresh("");
                            }).show();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> { if (valid(token)) refresh(ChatGptAccount.describe(e)); });
            }
        });
    }

    private void ping() {
        int token = begin("测试连接中，将使用少量订阅额度…");
        AiConfig cfg = ChatGptAccount.config(activity, prefs);
        worker.execute(() -> {
            AiClient.Response r = AiClient.ping(cfg, null);
            activity.runOnUiThread(() -> {
                if (valid(token)) refresh(r.ok ? "连接成功，已收到订阅模型回复" : r.error);
            });
        });
    }

    private void disconnect() {
        int token = begin("正在清除本机授权…");
        worker.execute(() -> {
            String result = account.logout();
            prefs.setChatGptModel("");
            activity.runOnUiThread(() -> { if (valid(token)) refresh(result); });
        });
    }
}
