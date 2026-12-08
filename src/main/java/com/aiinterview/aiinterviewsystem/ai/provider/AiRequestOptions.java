package com.aiinterview.aiinterviewsystem.ai.provider;

import com.aiinterview.aiinterviewsystem.ai.AiScene;
import org.springframework.lang.Nullable;

/**
 * 单次 AI 调用的请求级选项（provider-neutral）。
 *
 * <p>只承载"调用方希望本次请求额外指定的生成预算"与"本次调用所属业务场景"，
 * 不承载任何模型专属配置（模型名称、temperature、thinking、responseFormat 等仍由各 Provider 自行决定）：
 * <ul>
 *   <li>{@code maxTokens == null}：调用方不指定额外输出预算，Provider 保持原有默认行为；</li>
 *   <li>{@code maxTokens != null}：Provider 在自身能力范围内把该值作为本次请求的输出上限；
 *       不支持该能力的 Provider（如 Mock / Ollama 的既有实现）按 best-effort 忽略，不改变原有语义。</li>
 *   <li>{@code scene}：本次调用所属业务场景（T2-C 预算计数用）；不得由 Prompt 文本推断。</li>
 * </ul>
 *
 * <p>取值范围约束：非 null 时必须大于 0（0 与负数在模型侧无合法语义，属于编程错误，直接拒绝）。
 * 上限由模型服务端能力决定，本类不做业务侧猜测。
 *
 * <p>默认实例见 {@link #defaults()}，语义等价于"未指定任何请求级选项"。
 */
public record AiRequestOptions(Integer maxTokens, @Nullable AiScene scene) {

    public AiRequestOptions {
        if (maxTokens != null && maxTokens < 1) {
            throw new IllegalArgumentException("maxTokens must be greater than 0");
        }
    }

    /**
     * 兼容既有调用：只指定输出预算，不携带场景。
     */
    public AiRequestOptions(Integer maxTokens) {
        this(maxTokens, null);
    }

    /**
     * 不指定任何请求级选项（maxTokens 为 null），用于保持既有调用语义。
     */
    public static AiRequestOptions defaults() {
        return new AiRequestOptions(null, null);
    }

    /**
     * 只指定业务场景（不指定输出预算）。
     */
    public static AiRequestOptions of(AiScene scene) {
        return new AiRequestOptions(null, scene);
    }

    /**
     * 同时指定业务场景与输出预算。
     */
    public static AiRequestOptions of(AiScene scene, Integer maxTokens) {
        return new AiRequestOptions(maxTokens, scene);
    }

}

