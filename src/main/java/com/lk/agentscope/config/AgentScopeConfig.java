package com.lk.agentscope.config;

import io.agentscope.core.formatter.openai.DeepSeekFormatter;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.OpenAIChatModel;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import jakarta.annotation.PostConstruct;
import java.io.InputStream;
import java.nio.file.Paths;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.yaml.snakeyaml.Yaml;

/**
 * AgentScope 全局配置。
 *
 * <ul>
 *   <li>注册 DeepSeek 模型工厂到 {@link ModelRegistry}</li>
 *   <li>创建可复用的 {@link HarnessAgent} Bean</li>
 * </ul>
 */
@Configuration
public class AgentScopeConfig {

    private static final Logger log = LoggerFactory.getLogger(AgentScopeConfig.class);

    @Value("${deepseek.api-key:}")
    private String deepseekApiKey;

    /**
     * 在 Bean 初始化阶段注册 DeepSeek 工厂。
     * 之后整个应用都可以通过 {@code ModelRegistry.resolve("deepseek:deepseek-v4-pro")} 获取模型。
     */
    @PostConstruct
    public void registerDeepSeekFactory() {
        ModelRegistry.registerFactory("deepseek:(.+)", modelId -> {
            String modelName = modelId.substring("deepseek:".length());
            String apiKey = resolveApiKey();
            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalStateException(
                        "Cannot resolve DEEPSEEK_API_KEY. Set it via environment variable,"
                                + " system property, or application.yaml (deepseek.api-key).");
            }
            log.info("Creating DeepSeek model: {} (apiKey=***{})", modelId,
                    apiKey.length() > 6 ? apiKey.substring(apiKey.length() - 6) : "****");
            return OpenAIChatModel.builder()
                    .apiKey(apiKey)
                    .modelName(modelName)
                    .baseUrl("https://api.deepseek.com")
                    .formatter(new DeepSeekFormatter())
                    .stream(true)
                    .build();
        });
        log.info("DeepSeek model factory registered: deepseek:<model-name>");
    }

    /**
     * 创建一个演示用的 {@link HarnessAgent} Bean。
     *
     * <p>以 {@code prototype} 作用域创建，确保每次注入都是独立实例，
     * 避免多用户场景下 session 状态串扰。单用户调试时可改用 {@code singleton}。
     */
    @Bean
    public HarnessAgent demoAgent() {
        log.info("Creating demo HarnessAgent bean (name=note-taker)");
        return HarnessAgent.builder()
                .name("note-taker")
                .sysPrompt("你是一个帮助用户做笔记的助手。请记住用户告诉你的关键信息。用中文回复。")
                .model("deepseek:deepseek-v4-pro")
                .workspace(Paths.get(".agentscope/workspace"))
                .compaction(CompactionConfig.builder()
                        .triggerMessages(30)
                        .keepMessages(10)
                        .build())
                .build();
    }

    // ────────────────────────────────
    // 多来源 API Key 解析
    // ────────────────────────────────

    /**
     * 解析 DeepSeek API Key：环境变量 → 系统属性 → Spring 配置 → application.yaml。
     */
    private String resolveApiKey() {
        // 1. 环境变量
        String key = System.getenv("DEEPSEEK_API_KEY");
        if (key != null && !key.isBlank()) return key;

        // 2. 系统属性（-DDEEPSEEK_API_KEY=...）
        key = System.getProperty("DEEPSEEK_API_KEY");
        if (key != null && !key.isBlank()) return key;

        // 3. Spring 注入的配置值（已处理 ${ENV:default} 占位符）
        if (deepseekApiKey != null && !deepseekApiKey.isBlank()) return deepseekApiKey;

        // 4. 回退：直接读取 application.yaml（静态初始化时 Spring 尚未注入）
        return readFromApplicationYaml();
    }

    private static String readFromApplicationYaml() {
        try (InputStream in = AgentScopeConfig.class.getClassLoader()
                .getResourceAsStream("application.yaml")) {
            if (in != null) {
                Yaml yaml = new Yaml();
                Map<String, Object> config = yaml.load(in);
                @SuppressWarnings("unchecked")
                Map<String, Object> deepseek = (Map<String, Object>) config.get("deepseek");
                if (deepseek != null) {
                    String value = (String) deepseek.get("api-key");
                    if (value != null) {
                        return resolvePlaceholder(value);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Failed to read api-key from application.yaml: {}", e.getMessage());
        }
        return null;
    }

    /** 解析 Spring 风格的 {@code ${VAR:defaultValue}} 占位符。 */
    static String resolvePlaceholder(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.startsWith("${") && trimmed.endsWith("}")) {
            String inner = trimmed.substring(2, trimmed.length() - 1);
            int colon = inner.indexOf(':');
            if (colon > 0) {
                String envVal = System.getenv(inner.substring(0, colon));
                if (envVal != null && !envVal.isBlank()) return envVal;
                return inner.substring(colon + 1);
            } else {
                return System.getenv(inner);
            }
        }
        return value;
    }
}
