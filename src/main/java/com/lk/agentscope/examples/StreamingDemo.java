package com.lk.agentscope.examples;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEventType;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.formatter.openai.DeepSeekFormatter;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.OpenAIChatModel;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import java.nio.file.Paths;
import java.util.concurrent.CountDownLatch;

/**
 * 流式推理与工具调用监听 —— 把 {@code call(...)} 换成 {@code streamEvents(...)}
 * 就能实时拿到文本片段、工具调用等中间事件，适合 Web / TUI 渲染。
 *
 * <p>事件类型覆盖 agent 执行的完整生命周期：
 * <ul>
 *   <li>{@code AGENT_START / AGENT_END} —— 对话起止</li>
 *   <li>{@code MODEL_CALL_START / MODEL_CALL_END} —— 模型调用起止</li>
 *   <li>{@code TEXT_BLOCK_START / TEXT_BLOCK_DELTA / TEXT_BLOCK_END} —— 流式文本</li>
 *   <li>{@code THINKING_BLOCK_*} —— 模型思考过程</li>
 *   <li>{@code TOOL_CALL_START / TOOL_CALL_DELTA / TOOL_CALL_END} —— 工具调用</li>
 *   <li>{@code TOOL_RESULT_START / TOOL_RESULT_TEXT_DELTA / TOOL_RESULT_END} —— 工具结果</li>
 * </ul>
 *
 * <p><b>运行前准备：</b>设置 {@code DEEPSEEK_API_KEY} 环境变量。
 *
 * <p><b>运行方式：</b>
 * <pre>{@code
 *   mvn compile exec:java -Dexec.mainClass="com.lk.agentscope.examples.StreamingDemo"
 * }</pre>
 */
public class StreamingDemo {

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

    public static void main(String[] args) throws Exception {
        HarnessAgent agent = HarnessAgent.builder()
                .name("streaming-demo")
                .sysPrompt("你是一个简洁的助手，用中文回复。")
                .model("deepseek:deepseek-chat")
                .workspace(Paths.get(".agentscope/workspace"))
                .compaction(CompactionConfig.builder()
                        .triggerMessages(30)
                        .keepMessages(10)
                        .build())
                .build();

        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId("streaming-session")
                .userId("alice")
                .build();

        CountDownLatch done = new CountDownLatch(1);

        System.out.println("═══════════════════════════════════════");
        System.out.println(" 流式事件监听演示");
        System.out.println("═══════════════════════════════════════\n");
        System.out.print("Agent: ");

        agent.streamEvents(new UserMessage("帮我把今天的关键点列三条。"), ctx)
                .doOnNext(event -> {
                    AgentEventType type = event.getType();

                    switch (type) {
                        case TEXT_BLOCK_DELTA:
                            // 模型返回的流式文本片段 —— 追加到界面或标准输出
                            System.out.print(((TextBlockDeltaEvent) event).getDelta());
                            break;

                        case TOOL_CALL_START:
                            // 智能体即将调用工具 —— 展示调用名称
                            ToolCallStartEvent tc = (ToolCallStartEvent) event;
                            System.out.println("\n[tool] 🔧 " + tc.getToolCallName());
                            break;

                        case TOOL_CALL_DELTA:
                            // 工具调用参数流式传输 —— 增量追加
                            ToolCallDeltaEvent tcd = (ToolCallDeltaEvent) event;
                            System.out.print(tcd.getDelta());
                            break;

                        case THINKING_BLOCK_DELTA:
                            // 思考过程（支持 thinking 的模型会产出此事件）
                            // 默认不打印以保持输出整洁，取消下面注释即可查看：
                            // System.out.print("💭" + ((ThinkingBlockDeltaEvent) event).getDelta());
                            break;

                        case AGENT_END:
                            // 对话结束
                            System.out.println("\n\n✅ 对话完成");
                            break;

                        default:
                            // 其他事件：思考块、工具结果、回复结束等
                            break;
                    }
                })
                .doOnError(err -> {
                    System.err.println("\n❌ 出错: " + err.getMessage());
                    done.countDown();
                })
                .doOnComplete(() -> {
                    System.out.println("\n流已结束。");
                    done.countDown();
                })
                .subscribe();

        done.await();
        agent.close();
    }
}
