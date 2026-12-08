package com.aiinterview.aiinterviewsystem.ai.provider;

import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;

/**
 * AI Provider 抽象：场景 AI Service 与具体模型实现之间的统一调用契约。
 * 场景 AI Service 只依赖本接口，不直接依赖任何具体模型或实现类。
 *
 * 实现约束：
 * 1. 配置缺失、调用失败、超时、空响应、非 JSON 输出等一律抛出 {@link AiServiceException}；
 * 2. 返回值为统一调用结果 {@link AiCallResult}：content 为解析后的 JSON 根节点（对象或数组），
 *    provider / model / Token 为本次调用可获得的元数据（无法可靠获取时为 null），
 *    业务字段校验由上层场景 AI Service 完成。
 */
public interface AiProvider {

    /**
     * 调用模型并要求返回 JSON。
     *
     * @param systemPrompt 系统提示词
     * @param userContent  用户内容
     * @return 统一调用结果（content 为解析后的 JSON 根节点，可能是对象或数组）
     * @throws AiServiceException 配置缺失 / 调用失败 / 超时 / 空响应 / 非 JSON 时抛出
     */
    AiCallResult callForJson(String systemPrompt, String userContent);

    /**
     * 调用模型并要求返回 JSON，同时传入本次请求的请求级选项。
     *
     * <p>默认实现直接委托两参数方法：不支持请求级 {@code maxTokens} 的 Provider
     * （Mock / Ollama 的既有实现）因此<b>忽略</b>该选项，并保持原有调用语义完全不变；
     * 需要支持该选项的 Provider（DeepSeek）覆写本方法即可，两参数调用方不受影响。
     *
     * <p>实现约束：本方法<b>不得</b>修改任何全局配置（配置属性 / 模型默认 options），
     * 选项只对本次调用生效；{@code options} 为 null 时按 {@link AiRequestOptions#defaults()} 处理。
     *
     * @param systemPrompt 系统提示词
     * @param userContent  用户内容
     * @param options      本次请求的请求级选项（provider-neutral，不包含模型专属参数）
     * @return 统一调用结果（content 为解析后的 JSON 根节点，可能是对象或数组）
     * @throws AiServiceException 配置缺失 / 调用失败 / 超时 / 空响应 / 非 JSON 时抛出
     */
    default AiCallResult callForJson(String systemPrompt, String userContent, AiRequestOptions options) {
        return callForJson(systemPrompt, userContent);
    }

    /**
     * 当前 Provider 标识（deepseek / ollama / mock）。
     * 用于失败日志中 provider 字段的兜底取值（provider 列 NOT NULL）。
     */
    String providerName();

}
