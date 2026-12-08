package com.aiinterview.aiinterviewsystem.ai.provider;

import lombok.Data;
import tools.jackson.databind.JsonNode;

/**
 * AI Provider 统一调用结果：解析后的 JSON 内容 + 本次调用可获得的元数据。
 *
 * <p>空值语义（与 {@code ai_call_log} 表一致）：
 * <ul>
 * <li>{@code model} 为 null 表示无法可靠获取实际模型名称；</li>
 * <li>三个 Token 字段为 null 表示未知/未提供；0 仅用于上游元数据明确报告为零的情况；</li>
 * <li>不得因解析失败、响应为空或 Provider 异常而构造虚假的成功结果。</li>
 * </ul>
 */
@Data
public class AiCallResult {

    /** AI 返回的 JSON 根节点（对象或数组） */
    private final JsonNode content;

    /** 实际使用的 Provider 标识：deepseek / ollama / mock */
    private final String provider;

    /** 实际请求的模型名称；Provider 未指定时为 null（与响应元数据 {@link #model} 相互独立） */
    private final String requestModel;

    /** 实际模型名称；无法可靠获取时为 null */
    private final String model;

    /** 输入 Token 数；未知为 null */
    private final Integer promptTokens;

    /** 输出 Token 数；未知为 null */
    private final Integer completionTokens;

    /** 总 Token 数；未知为 null */
    private final Integer totalTokens;

    private AiCallResult(JsonNode content, String provider, String requestModel, String model,
                         Integer promptTokens, Integer completionTokens, Integer totalTokens) {
        this.content = content;
        this.provider = provider;
        this.requestModel = requestModel;
        this.model = model;
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.totalTokens = totalTokens;
    }

    /** 无元数据场景（如 Mock）：除 content / provider 外全部为 null。 */
    public static AiCallResult of(JsonNode content, String provider) {
        return new AiCallResult(content, provider, null, null, null, null, null);
    }

    /** 指定实际请求模型、但无响应/Token 元数据场景：model 与 Token 为 null，仅记录 requestModel。 */
    public static AiCallResult of(JsonNode content, String provider, String requestModel) {
        return new AiCallResult(content, provider, requestModel, null, null, null, null);
    }

    /** 完整元数据场景：由 Provider 从响应元数据提取后组装（requestModel 缺省为 null）。 */
    public static AiCallResult of(JsonNode content, String provider, String model,
                                  Integer promptTokens, Integer completionTokens, Integer totalTokens) {
        return new AiCallResult(content, provider, null, model, promptTokens, completionTokens, totalTokens);
    }

    /** 完整元数据 + 实际请求模型场景：Provider 已知请求模型与响应元数据时使用。 */
    public static AiCallResult of(JsonNode content, String provider, String requestModel, String model,
                                  Integer promptTokens, Integer completionTokens, Integer totalTokens) {
        return new AiCallResult(content, provider, requestModel, model, promptTokens, completionTokens, totalTokens);
    }

    /**
     * 总 Token 的唯一取值规则（各 Provider 统一使用，不各自伪造或估算）：
     * <ol>
     * <li>上游明确提供总 Token → 保留上游值（优先）；</li>
     * <li>未提供但输入、输出 Token 均已知 → 相加计算；</li>
     * <li>其余情况（任一不可信）→ null（未知），不估算。</li>
     * </ol>
     */
    public static Integer resolveTotalTokens(Integer upstreamTotal, Integer promptTokens, Integer completionTokens) {
        if (upstreamTotal != null) {
            return upstreamTotal;
        }
        if (promptTokens != null && completionTokens != null) {
            return promptTokens + completionTokens;
        }
        return null;
    }

}
