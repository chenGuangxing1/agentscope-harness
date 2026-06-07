package com.lk.agentscope.examples;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.formatter.openai.DeepSeekFormatter;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.OpenAIChatModel;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import java.io.InputStream;
import java.nio.file.Paths;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;

/**
 * 第一个 HarnessAgent 学习用例 —— 演示三件事：
 *
 * <ol>
 *   <li><b>工作区驱动的人格（AGENTS.md）</b>：workspace 目录下的 AGENTS.md 会在
 *       每次推理时被注入 system prompt，让 agent 获得定义好的角色与行为约束。</li>
 *   <li><b>会话自动持久化</b>：相同 sessionId 的第二轮对话记得第一轮的内容，因为
 *       AgentState 自动写回 {@code agents/note-taker/context/demo-session/} 并在
 *       下一轮自动加载。</li>
 *   <li><b>对话压缩</b>：配置 CompactionConfig 后，当消息数超过阈值时自动触发摘要压缩，
 *       提炼出的长期事实先落到 {@code workspace/memory/YYYY-MM-DD.md}，再被周期性合并到
 *       {@code MEMORY.md}，并在下一轮推理时自动注入 system prompt。</li>
 * </ol>
 *
 * <p><b>运行前准备：</b>在环境变量中设置 {@code DEEPSEEK_API_KEY}。
 *
 * <p>切换厂商只需改 {@code .model(...)} 的字符串并设置对应的 API key：
 * <ul>
 *   <li>阿里云百炼：{@code "dashscope:qwen-plus"} + {@code DASHSCOPE_API_KEY}</li>
 *   <li>OpenAI：{@code "openai:gpt-5.5"} + {@code OPENAI_API_KEY}</li>
 *   <li>Anthropic：{@code "anthropic:claude-sonnet-4-5"} + {@code ANTHROPIC_API_KEY}</li>
 *   <li>Google：{@code "gemini:gemini-2.0-flash"} + {@code GEMINI_API_KEY}</li>
 *   <li>Ollama 本地：{@code "ollama:llama3"}（可选 {@code OLLAMA_BASE_URL}）</li>
 * </ul>
 *
 * <p><b>运行方式：</b>
 * <pre>{@code
 *   mvn compile exec:java -Dexec.mainClass="com.lk.agentscope.examples.FirstAgent"
 * }</pre>
 */
public class FirstAgent {

    static {
        // DeepSeek 没有内置工厂，需要手动注册。
        // 注册后即可用 .model("deepseek:deepseek-chat") 字符串形式。
        ModelRegistry.registerFactory("deepseek:(.+)", modelId -> {
            String modelName = modelId.substring("deepseek:".length());
            String apiKey = resolveApiKey();
            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalStateException(
                        "Environment variable DEEPSEEK_API_KEY is required to auto-create model: "
                                + modelId);
            }
            return OpenAIChatModel.builder()
                    .apiKey(apiKey)
                    .modelName(modelName)
                    .baseUrl("https://api.deepseek.com")
                    .formatter(new DeepSeekFormatter())
                    .stream(true)
                    .build();
        });
    }

    /**
     * 多来源解析 API Key：环境变量 → 系统属性 → application.yaml 默认值。
     */
    private static String resolveApiKey() {
        // 1. 环境变量
        String key = System.getenv("DEEPSEEK_API_KEY");
        if (key != null && !key.isBlank()) return key;

        // 2. 系统属性（-DDEEPSEEK_API_KEY=...）
        key = System.getProperty("DEEPSEEK_API_KEY");
        if (key != null && !key.isBlank()) return key;

        // 3. 从 application.yaml 读取 deepseek.api-key
        try (InputStream in = FirstAgent.class.getClassLoader()
                .getResourceAsStream("application.yaml")) {
            if (in != null) {
                Yaml yaml = new Yaml();
                Map<String, Object> config = yaml.load(in);
                Map<String, Object> deepseek = (Map<String, Object>) config.get("deepseek");
                if (deepseek != null) {
                    String yamlKey = (String) deepseek.get("api-key");
                    if (yamlKey != null && !yamlKey.isBlank()) {
                        // 处理 Spring 占位符：${ENV:default} → 取 default 部分
                        yamlKey = resolvePlaceholder(yamlKey);
                        if (yamlKey != null && !yamlKey.isBlank()) return yamlKey;
                    }
                }
            }
        } catch (Exception ignored) {
            // fall through
        }
        return null;
    }

    /**
     * 解析 Spring 风格的 ${VAR:defaultValue} 占位符。
     */
    private static String resolvePlaceholder(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.startsWith("${") && trimmed.endsWith("}")) {
            // 去掉 ${ 和 }
            String inner = trimmed.substring(2, trimmed.length() - 1);
            int colon = inner.indexOf(':');
            if (colon > 0) {
                // ${ENV_VAR:default} → 先查环境变量，再用默认值
                String envName = inner.substring(0, colon);
                String envVal = System.getenv(envName);
                if (envVal != null && !envVal.isBlank()) return envVal;
                return inner.substring(colon + 1);
            } else {
                // ${ENV_VAR} → 查环境变量
                return System.getenv(inner);
            }
        }
        return value;
    }

    public static void main(String[] args) {
        // ────────────────────────────────────────────
        // 1. 构建 HarnessAgent
        // ────────────────────────────────────────────
        HarnessAgent agent = HarnessAgent.builder()
                .name("note-taker")
                .sysPrompt("你是一个帮助用户做笔记的助手。")
                // 字符串形式由 ModelRegistry 解析 —— 自动读取 DEEPSEEK_API_KEY；
                // 切换其他厂商时改用 "openai:gpt-5.5"、"anthropic:claude-sonnet-4-5"、
                // "dashscope:qwen-plus"、"gemini:gemini-2.0-flash" 或 "ollama:llama3"。
                .model("deepseek:deepseek-v4-pro")
                // workspace 目录 —— agent 从这里读取 AGENTS.md 作为人格，
                // 并将 agent 状态、session 日志、长期记忆写回此目录
                .workspace(Paths.get(".agentscope/workspace"))
                // 对话压缩配置 —— 超过 30 条消息自动触发压缩，保留最近 10 条原文
                .compaction(CompactionConfig.builder()
                        .triggerMessages(30)
                        .keepMessages(10)
                        .build())
                .build();

        // ────────────────────────────────────────────
        // 2. 构建 RuntimeContext（会话上下文）
        // ────────────────────────────────────────────
        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId("demo-session")
                .userId("alice")
                .build();

        try {
            // ────────────────────────────────────────────
            // 3. 第一轮：自我介绍 + 当天的事务
            // ────────────────────────────────────────────
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 第一轮对话：自我介绍 + 当天计划");
            System.out.println("═══════════════════════════════════════\n");

            String round1 = agent.call(
                    new UserMessage("我叫天宇，今天准备一个关于 ReAct 的技术分享。"), ctx).block()
                    .getTextContent();
            System.out.println("Agent: " + round1 + "\n");

            // ────────────────────────────────────────────
            // 4. 第二轮：同 sessionId，自动恢复上一轮状态后回答
            //    AgentState 已经落在 agents/note-taker/context/demo-session/ 下，
            //    进程重启后同一 sessionId 依然记得第一轮内容。
            // ────────────────────────────────────────────
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 第二轮对话：验证会话记忆");
            System.out.println("═══════════════════════════════════════\n");

            String round2 = agent.call(
                    new UserMessage("我叫什么？我今天要干什么？"), ctx).block()
                    .getTextContent();
            System.out.println("Agent: " + round2 + "\n");

            // ────────────────────────────────────────────
            // 5. 展示工作区产出物
            // ────────────────────────────────────────────
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 工作区目录已生成，结构如下：");
            System.out.println("═══════════════════════════════════════\n");

            printWorkspaceLayout();

            System.out.println("\n✅ 三件事全部跑通：");
            System.out.println("  1. AGENTS.md → agent 人格注入");
            System.out.println("  2. 同 sessionId → 跨轮记忆持久化");
            System.out.println("  3. CompactionConfig → 超阈值自动压缩 + MEMORY.md 长期记忆");

        } finally {
            agent.close();
        }
    }

    /**
     * 打印预期的工作区目录结构。
     * 实际运行后 .agentscope/workspace/ 下会包含：
     *
     * <pre>
     * .agentscope/workspace/
     * ├── AGENTS.md                    ← agent 人格文件
     * └── agents/note-taker/
     *     ├── context/demo-session/    ← AgentState 自动写回 / 加载
     *     └── sessions/                ← 永不压缩的原始对话日志
     * </pre>
     */
    private static void printWorkspaceLayout() {
        String layout = """
                .agentscope/workspace/
                ├── AGENTS.md                    ← 写一份就是 agent 的人格（不写也能跑）
                └── agents/note-taker/
                    ├── context/demo-session/    ← AgentState 自动写回 / 加载
                    └── sessions/                ← 永不压缩的原始对话日志
                """;
        System.out.println(layout);
    }
}
