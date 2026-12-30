import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.finder.AgentPrompt;
import com.freereader.android.core.finder.AgentSession;
import com.freereader.android.core.finder.AgentTools;
import com.freereader.android.core.finder.BookQuery;
import com.freereader.android.finder.AiHttp;

import java.util.ArrayList;
import java.util.List;

/**
 * 真模型探针（JVM，不进 run-tests）：用环境变量 DEEPSEEK_API_KEY 走与 App 相同的 AiClient/AiHttp/AgentSession，
 * 浏览器用 mock（返回一个假搜索页快照），验证「模型会按提示词调用工具、finish 产出候选」。
 * 用法: DEEPSEEK_API_KEY=... java -cp out AgentProbe ["查询词"]
 */
public final class AgentProbe {

    public static void main(String[] args) throws Exception {
        String key = System.getenv("DEEPSEEK_API_KEY");
        if (key == null || key.trim().isEmpty()) {
            System.out.println("NO KEY: set DEEPSEEK_API_KEY");
            System.exit(2);
        }
        String query = args.length > 0 ? args[0] : "Pride and Prejudice";
        AiConfig cfg = new AiConfig();
        cfg.baseUrl = "https://api.deepseek.com";
        cfg.apiKey = key.trim();
        cfg.model = "deepseek-flash";
        cfg.maxSteps = 4;

        AiClient.Response ping = AiClient.ping(cfg, new AiHttp());
        System.out.println("ping ok=" + ping.ok + " content=" + ping.content + " tokens=" + ping.promptTokens
                + "+" + ping.completionTokens + (ping.ok ? "" : " err=" + ping.error));
        if (!ping.ok) System.exit(3);

        final List<String> opened = new ArrayList<>();
        AgentSession.Browser fake = new AgentSession.Browser() {
            @Override
            public String open(String url) {
                opened.add(url);
                return "{\"title\":\"搜索结果\",\"url\":" + com.freereader.android.core.util.JsonOut.quote(url)
                        + ",\"text\":\"Project Gutenberg 的《Pride and Prejudice》纯文本：https://www.gutenberg.org/ebooks/1342.txt.utf-8 （TXT，772KB）\","
                        + "\"links\":[{\"i\":1,\"t\":\"Pride and Prejudice by Jane Austen - Free Ebook\",\"u\":\"https://www.gutenberg.org/ebooks/1342.txt.utf-8\"},"
                        + "{\"i\":2,\"t\":\"无关广告\",\"u\":\"https://example.com/ad\"}]}";
            }

            @Override
            public String click(int index) {
                return open("clicked-" + index);
            }

            @Override
            public String clickText(String text) {
                return open("text-" + text);
            }

            @Override
            public String back() {
                return open("back");
            }

            @Override
            public String snapshot() {
                return open("snap");
            }

            @Override
            public void waitLogin() {
                System.out.println("  (mock wait_login called)");
            }
        };
        AgentSession.Outcome o = AgentSession.run(BookQuery.parse(query), query, cfg, fake, new AiHttp(),
                new AgentSession.Listener() {
                    @Override
                    public void onStep(int step, String message) {
                        System.out.println("  step" + step + ": " + message);
                    }

                    @Override
                    public void onTool(String name, String summary) {
                        System.out.println("    -> tool " + name + " " + summary);
                    }
                });
        System.out.println("outcome status=" + o.status + " steps=" + o.steps + " note=" + o.note + " error=" + o.error);
        for (String t : o.trace) System.out.println("  trace " + t);
        for (var c : o.candidates) {
            System.out.println("  cand 《" + c.title + "》 " + c.author + " [" + c.format + "] " + c.downloadUrl
                    + (c.needsLogin ? " needsLogin" : ""));
        }
        System.out.println("opened=" + opened);
        System.out.println("tools=" + AgentTools.definitions().size() + " promptLen=" + AgentPrompt.SYSTEM.length());
        if (!"DONE".equals(o.status)) System.exit(4);
        System.out.println("AGENT PROBE OK");
    }
}
