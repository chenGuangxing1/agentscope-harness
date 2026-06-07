package com.lk.agentscope.controller;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEventType;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.message.UserMessage;
import io.agentscope.harness.agent.HarnessAgent;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * AgentScope 演示控制器 —— 通过 HTTP 接口驱动 HarnessAgent。
 *
 * <h3>端点一览</h3>
 * <table>
 *   <tr><th>方法</th><th>路径</th><th>说明</th></tr>
 *   <tr><td>POST</td><td>/api/demo/chat</td><td>单轮对话</td></tr>
 *   <tr><td>GET</td><td>/api/demo/first-agent</td><td>两轮记忆验证（AGENTS.md 人格 + 会话持久化）</td></tr>
 *   <tr><td>GET</td><td>/api/demo/streaming</td><td>SSE 流式输出 + 工具调用事件</td></tr>
 *   <tr><td>GET</td><td>/api/demo/compaction</td><td>多轮对话触发压缩 + 验证记忆完整性</td></tr>
 * </table>
 *
 * <p>切换厂商：修改 {@code AgentScopeConfig} 中的 {@code .model(...)} 即可。
 */
@RestController
@RequestMapping("/api/demo")
public class DemoController {

    private static final Logger log = LoggerFactory.getLogger(DemoController.class);

    private final HarnessAgent demoAgent;

    public DemoController(HarnessAgent demoAgent) {
        this.demoAgent = demoAgent;
    }

    // ═══════════════════════════════════════════════════════════
    // POST /api/demo/chat — 单轮对话
    // ═══════════════════════════════════════════════════════════

    /**
     * 单轮对话。
     *
     * <pre>
     * curl -X POST "http://localhost:8080/api/demo/chat?sessionId=s1&userId=alice"
     *   -H "Content-Type: text/plain"
     *   -d "帮我列出今天的三个待办事项。"
     * </pre>
     */
    @PostMapping("/chat")
    public Mono<Map<String, Object>> chat(
            @RequestBody String message,
            @RequestParam(defaultValue = "default-session") String sessionId,
            @RequestParam(defaultValue = "anonymous") String userId) {

        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId(sessionId).userId(userId).build();

        return demoAgent.call(new UserMessage(message), ctx)
                .map(response -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("sessionId", sessionId);
                    result.put("userId", userId);
                    result.put("input", message);
                    result.put("output", response.getTextContent());
                    return result;
                });
    }

    // ═══════════════════════════════════════════════════════════
    // GET /api/demo/first-agent — 工作区人格 + 会话持久化
    // ═══════════════════════════════════════════════════════════

    /**
     * 演示工作区驱动的 AGENTS.md 人格 + 同 sessionId 的跨轮记忆持久化。
     *
     * <pre>
     * curl "http://localhost:8080/api/demo/first-agent?sessionId=my-session&userId=alice"
     * </pre>
     *
     * <p>两次请求相同 sessionId → 第二轮记得第一轮的内容。
     */
    @GetMapping("/first-agent")
    public Mono<Map<String, Object>> firstAgent(
            @RequestParam(defaultValue = "demo-session") String sessionId,
            @RequestParam(defaultValue = "alice") String userId) {

        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId(sessionId).userId(userId).build();

        // 第一轮：自我介绍 + 当天计划
        Mono<String> round1 = demoAgent
                .call(new UserMessage("我叫天宇，今天准备一个关于 ReAct 的技术分享。"), ctx)
                .map(r -> r.getTextContent());

        // 第二轮：同 sessionId，验证记忆
        Mono<String> round2 = demoAgent
                .call(new UserMessage("我叫什么？我今天要干什么？"), ctx)
                .map(r -> r.getTextContent());

        return round1.zipWith(round2).map(tuple -> {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("sessionId", sessionId);
            result.put("userId", userId);
            result.put("round1_input", "我叫天宇，今天准备一个关于 ReAct 的技术分享。");
            result.put("round1_output", tuple.getT1());
            result.put("round2_input", "我叫什么？我今天要干什么？");
            result.put("round2_output", tuple.getT2());
            result.put("personalitySource", "AGENTS.md");
            result.put("workspace", ".agentscope/workspace");
            return result;
        });
    }

    // ═══════════════════════════════════════════════════════════
    // GET /api/demo/streaming — SSE 流式输出
    // ═══════════════════════════════════════════════════════════

    /**
     * SSE 流式输出演示 —— 实时推送文本片段和工具调用事件。
     *
     * <pre>
     * curl -N "http://localhost:8080/api/demo/streaming?sessionId=s1&userId=alice"
     * </pre>
     */
    @GetMapping(value = "/streaming", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> streaming(
            @RequestParam(defaultValue = "streaming-session") String sessionId,
            @RequestParam(defaultValue = "alice") String userId) {

        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId(sessionId).userId(userId).build();

        return demoAgent
                .streamEvents(new UserMessage("帮我把今天的关键点列三条。"), ctx)
                .map(event -> {
                    AgentEventType type = event.getType();
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("type", type.name());

                    switch (type) {
                        case TEXT_BLOCK_DELTA -> {
                            String delta = ((TextBlockDeltaEvent) event).getDelta();
                            payload.put("delta", delta);
                        }
                        case TOOL_CALL_START -> {
                            String toolName = ((ToolCallStartEvent) event).getToolCallName();
                            payload.put("toolName", toolName);
                        }
                        case TOOL_CALL_DELTA -> {
                            String delta = ((ToolCallDeltaEvent) event).getDelta();
                            payload.put("delta", delta);
                        }
                        case AGENT_END -> payload.put("message", "对话完成");
                        default -> {
                            // 跳过中间事件（block start/end 等），只记录类型
                            return ServerSentEvent.<String>builder()
                                    .id(type.name())
                                    .event("agent-event")
                                    .data("{\"type\":\"" + type.name() + "\"}")
                                    .build();
                        }
                    }

                    return ServerSentEvent.<String>builder()
                            .id(type.name())
                            .event("agent-event")
                            .data(payload.toString())
                            .build();
                })
                .timeout(Duration.ofSeconds(60))
                .doOnComplete(() -> log.info("Streaming SSE completed"))
                .doOnError(err -> log.error("Streaming SSE error: {}", err.getMessage()));
    }

    // ═══════════════════════════════════════════════════════════
    // GET /api/demo/compaction — 多轮对话 + 压缩验证
    // ═══════════════════════════════════════════════════════════

    /**
     * 对话压缩演示 —— 多轮对话累积后触发摘要压缩，验证记忆完整性。
     *
     * <pre>
     * curl "http://localhost:8080/api/demo/compaction?sessionId=c1&userId=alice"
     * </pre>
     *
     * <p>注意：压缩阈值为 30 条消息，此端点仅做 5 轮演示说明压缩机制，
     * 实际触发需要更多轮次。将 triggerMessages 调低（如 6）即可快速触发。
     */
    @GetMapping("/compaction")
    public Mono<Map<String, Object>> compaction(
            @RequestParam(defaultValue = "compaction-demo") String sessionId,
            @RequestParam(defaultValue = "alice") String userId) {

        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId(sessionId).userId(userId).build();

        // 逐轮串行执行，每轮依赖上一轮的上下文
        return demoAgent
                .call(new UserMessage(
                        "我叫天宇，今年 28 岁。今天下午 3 点要在 3 楼大会议室做 ReAct 技术分享。"
                                + "我最喜欢 Java 和 Python。"), ctx)
                .flatMap(r1 -> demoAgent.call(new UserMessage(
                        "我的分享主题是 'ReAct 模式在企业级应用中的实践'，预计 20 人参加。"), ctx)
                        .map(r2 -> new String[] {
                                r1.getTextContent(), r2.getTextContent() }))
                .flatMap(prev -> demoAgent.call(new UserMessage(
                        "我还需要准备 PPT，你有什么建议？"), ctx)
                        .map(r3 -> {
                            Map<String, Object> result = new LinkedHashMap<>();
                            result.put("sessionId", sessionId);
                            result.put("round1", prev[0]);
                            result.put("round2", prev[1]);
                            result.put("round3", r3.getTextContent());
                            return result;
                        }))
                .flatMap(result -> demoAgent.call(new UserMessage(
                        "帮我整理一下你需要记住的关于我的所有信息。"), ctx)
                        .map(r4 -> {
                            result.put("round4_summary", r4.getTextContent());
                            return result;
                        }))
                .flatMap(result -> demoAgent.call(new UserMessage(
                        "我叫什么名字？我多大？下午要做什么？分享主题是什么？"), ctx)
                        .map(r5 -> {
                            result.put("round5_memory_check", r5.getTextContent());
                            result.put("compactionNote",
                                    "CompactionConfig: triggerMessages=30, keepMessages=10. "
                                            + "超阈值后旧消息被摘要压缩，核心事实保留。"
                                            + "flushBeforeCompact=true → 长期记忆写入 memory/。"
                                            + "下一轮推理时 MEMORY.md 自动注入 system prompt。");
                            return result;
                        }));
    }
}
