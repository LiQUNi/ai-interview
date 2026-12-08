package com.aiinterview.aiinterviewsystem.ai.client;

import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.ResponseFormat;

/**
 * AI 调用 Prompt 级选项：JSON 对象输出 + 低温度保证结构化输出稳定。
 *
 * <p>模型固定为 {@code deepseek-flash}（{@code DeepSeekApi.ChatModel} 枚举中无该 ID，
 * 需使用字符串重载），并显式关闭 thinking：保持旧 {@code deepseek-chat} 的非思考行为，
 * 使 temperature 生效、输出预算全部用于正文。
 */
public final class AiOptions {

    private AiOptions() {
    }

    public static ChatOptions jsonObjectOptions() {
        return DeepSeekChatOptions.builder()
                .model("deepseek-flash")
                .temperature(0.2)
                .responseFormat(ResponseFormat.builder()
                        .type(ResponseFormat.Type.JSON_OBJECT)
                        .build())
                .disableThinking()
                .build();
    }

    /**
     * 在 {@link #jsonObjectOptions()} 的基础上派生"指定输出预算"的 Prompt 级选项。
     *
     * <p>必须从现有选项 <b>mutate</b> 派生（Prompt 级 options 会整体替换模型默认 options，
     * 不合并）：这样 model / temperature / responseFormat=JSON_OBJECT 全部保留，
     * 只覆盖 maxTokens 一个字段。
     *
     * @param maxTokens 本次请求的输出上限；{@code null} 表示不指定，退化为 {@link #jsonObjectOptions()}
     */
    public static ChatOptions jsonObjectOptions(Integer maxTokens) {
        ChatOptions base = jsonObjectOptions();
        if (maxTokens == null) {
            return base;
        }
        // jsonObjectOptions() 的唯一实现固定构造 DeepSeekChatOptions，强转安全
        DeepSeekChatOptions.Builder builder = ((DeepSeekChatOptions) base).mutate();
        builder.maxTokens(maxTokens);
        return builder.build();
    }

}
