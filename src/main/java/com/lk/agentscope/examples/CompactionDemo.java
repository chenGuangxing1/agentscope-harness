package com.lk.agentscope.examples;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.formatter.openai.DeepSeekFormatter;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.OpenAIChatModel;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import java.nio.file.Paths;

/**
 * 对话压缩深度演示 —— 演示超阈值后自动压缩 + 长期事实落到 MEMORY.md。
 *
 * <p>工作流程：
 * <ol>
 *   <li>创建一个极低压缩阈值的 agent（8 条消息触发，保留 3 条原文）</li>
 *   <li>第一轮：用户分享多个关键信息（姓名、计划、偏好）</li>
 *   <li>后续轮次：不断追加新消息，使总消息数超过压缩阈值</li>
 *   <li>压缩触发后：旧消息被摘要替代，但核心事实被保留</li>
 *   <li>验证轮：询问 agent 早期信息，确认压缩后依然记得</li>
 * </ol>
 *
 * <p>压缩时的行为：
 * <ul>
 *   <li>超过 {@code triggerMessages} 条消息 → 自动触发摘要压缩</li>
 *   <li>保留最近 {@code keepMessages} 条消息原文不动</li>
 *   <li>其余消息被模型摘要压缩为一段精炼文本</li>
 *   <li>{@code flushBeforeCompact=true}（默认）→ 压缩前将长期记忆
 *       写入 {@code workspace/memory/YYYY-MM-DD.md}</li>
 *   <li>{@code offloadBeforeCompact=true}（默认）→ 压缩前将原始消息
 *       完整保存到 {@code sessions/} 目录下的 JSONL 日志</li>
 *   <li>多次压缩后的记忆碎片由 {@code MemoryConsolidator} 周期性合并到
 *       {@code workspace/MEMORY.md}</li>
 *   <li>下一轮推理时，{@code MEMORY.md} 自动注入 system prompt</li>
 * </ul>
 *
 * <p>压缩前后示意：
 * <pre>{@code
 *   压缩前: [Sys, U1, A1, U2, A2, ..., U10, A10]  ← 10 条消息
 *   触发条件: triggerMessages=8
 *   压缩后: [Sys, Summary(U1..A6), U7, A7, U8, A8]  ← 摘要 + 最后 3 条原文
 * }</pre>
 *
 * <p><b>运行前准备：</b>设置 {@code DEEPSEEK_API_KEY} 环境变量。
 *
 * <p><b>运行方式：</b>
 * <pre>{@code
 *   mvn compile exec:java -Dexec.mainClass="com.lk.agentscope.examples.CompactionDemo"
 * }</pre>
 */
public class CompactionDemo {

    static {
        // DeepSeek 没有内置工厂，需要手动注册
        ModelRegistry.registerFactory("deepseek:(.+)", modelId -> {
            String modelName = modelId.substring("deepseek:".length());
            String apiKey = System.getenv("DEEPSEEK_API_KEY");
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

    public static void main(String[] args) {
        // 关键配置：极低的压缩阈值以便快速触发
        HarnessAgent agent = HarnessAgent.builder()
                .name("note-taker")
                .sysPrompt("你是一个帮助用户做笔记的助手。请记住用户告诉你的所有关键信息。用中文回复。")
                .model("deepseek:deepseek-chat")
                .workspace(Paths.get(".agentscope/workspace"))
                // ★ 压缩阈值调到最低：8 条消息触发，保留 3 条原文
                // 默认 flushBeforeCompact=true → 压缩前将记忆写入 memory/
                // 默认 offloadBeforeCompact=true → 压缩前将会话备份到 sessions/
                .compaction(CompactionConfig.builder()
                        .triggerMessages(8)
                        .keepMessages(3)
                        .build())
                .build();

        // 固定会话 —— 所有对话在同一个 session 中累积
        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId("compaction-demo")
                .userId("alice")
                .build();

        try {
            // ═══════════════════════════════════════
            // 第 1 轮：写入多个需要记忆的关键信息
            // ═══════════════════════════════════════
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 第 1 轮：分享个人信息和计划");
            System.out.println("═══════════════════════════════════════\n");

            String r1 = agent.call(new UserMessage(
                    "我叫天宇，今年 28 岁，是一名软件工程师。"
                            + "今天下午 3 点我要做一个关于 ReAct 模式的技术分享，"
                            + "地点在 3 楼大会议室。"
                            + "我最喜欢的编程语言是 Java 和 Python。"), ctx)
                    .block()
                    .getTextContent();
            System.out.println("Agent: " + r1 + "\n");

            // ═══════════════════════════════════════
            // 第 2 轮：追加信息
            // ═══════════════════════════════════════
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 第 2 轮：补充更多信息");
            System.out.println("═══════════════════════════════════════\n");

            String r2 = agent.call(new UserMessage(
                    "对了，我的分享主题具体是 'ReAct 模式在企业级应用中的实践'，"
                            + "预计有 20 人参加。"), ctx)
                    .block()
                    .getTextContent();
            System.out.println("Agent: " + r2 + "\n");

            // ═══════════════════════════════════════
            // 第 3 轮：继续追加信息（累积消息数）
            // ═══════════════════════════════════════
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 第 3 轮：继续对话");
            System.out.println("═══════════════════════════════════════\n");

            String r3 = agent.call(new UserMessage(
                    "我还需要准备一些 PPT 材料，你有什么建议吗？"), ctx)
                    .block()
                    .getTextContent();
            System.out.println("Agent: " + r3 + "\n");

            // ═══════════════════════════════════════
            // 第 4 轮：再追加一轮（此时总消息数 ≈ 10，超过 triggerMessages=8）
            // CompactionMiddleware 会在下一次推理时触发压缩
            // ═══════════════════════════════════════
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 第 4 轮：追问细节（可能触发压缩）");
            System.out.println("═══════════════════════════════════════\n");

            String r4 = agent.call(new UserMessage(
                    "帮我整理一下目前你需要记住的关于我的所有信息。"), ctx)
                    .block()
                    .getTextContent();
            System.out.println("Agent: " + r4 + "\n");

            // ═══════════════════════════════════════
            // 第 5 轮：压缩后验证记忆完整性
            // 此时旧消息已被摘要替代，但关键事实应该被保留
            // ═══════════════════════════════════════
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 第 5 轮：压缩后验证记忆完整性");
            System.out.println("═══════════════════════════════════════\n");

            String r5 = agent.call(new UserMessage(
                    "我叫什么名字？我多大？我下午要做什么？"
                            + "我的分享主题是什么？"), ctx)
                    .block()
                    .getTextContent();
            System.out.println("Agent: " + r5 + "\n");

            // ═══════════════════════════════════════
            // 展示压缩相关的工作区产出
            // ═══════════════════════════════════════
            System.out.println("═══════════════════════════════════════");
            System.out.println(" 工作区产出物说明");
            System.out.println("═══════════════════════════════════════\n");

            printCompactionArtifacts();

        } finally {
            agent.close();
        }
    }

    /**
     * 打印压缩产出的工作区文件说明。
     */
    private static void printCompactionArtifacts() {
        String info = """
                压缩后，工作区目录将包含以下与压缩相关的产出物：

                .agentscope/workspace/
                ├── AGENTS.md                         ← agent 人格定义
                ├── MEMORY.md                         ← 合并后的长期记忆（周期性合并）
                ├── memory/
                │   └── YYYY-MM-DD.md                 ← 每次压缩前刷出的长期事实
                └── agents/note-taker/
                    ├── context/compaction-demo/       ← AgentState（含压缩后的摘要）
                    └── sessions/                      ← 永不压缩的完整对话日志（JSONL）

                关键机制：
                1. flushBeforeCompact=true → MemoryFlushManager 在压缩前调用模型
                   从旧消息中提炼长期事实 → 写入 memory/YYYY-MM-DD.md
                2. offloadBeforeCompact=true → 原始消息完整保存到 sessions/ JSONL
                3. MemoryConsolidator 后台周期性将 memory/*.md 合并为 MEMORY.md
                4. 下一轮推理时 WorkspaceContextMiddleware 将 MEMORY.md 注入 system prompt
                """;
        System.out.println(info);
    }
}
