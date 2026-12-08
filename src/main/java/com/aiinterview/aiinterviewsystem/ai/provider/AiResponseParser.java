package com.aiinterview.aiinterviewsystem.ai.provider;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Provider 层公共响应解析工具：从 ChatResponse 中提取文本并解析为 JSON。
 * 供 {@link DeepSeekAiProvider} 与 {@link OllamaAiProvider} 复用，
 * 统一处理空响应、markdown 代码块围栏、首尾噪声包裹等模型输出形态。
 * 仅包内可见，不属于对外 API。
 */
@Slf4j
final class AiResponseParser {

    private AiResponseParser() {
    }

    static String extractText(ChatResponse response) {
        if (response == null || response.getResult() == null
                || response.getResult().getOutput() == null
                || response.getResult().getOutput().getText() == null) {
            throw new AiServiceException(AiErrorType.EMPTY_RESPONSE, "AI返回空结果");
        }
        String text = response.getResult().getOutput().getText().trim();
        if (text.isEmpty()) {
            throw new AiServiceException(AiErrorType.EMPTY_RESPONSE, "AI返回空结果");
        }
        return text;
    }

    /**
     * JSON 解析失败时可用于诊断的元数据（全部为原始值，缺失为 null）。
     * 只包含长度、Token、模型与结束原因，不包含任何响应正文。
     */
    private record Diagnostics(String provider,
                               String requestModel,
                               String responseModel,
                               String finishReason,
                               Integer promptTokens,
                               Integer completionTokens,
                               Integer totalTokens,
                               int responseTextLength) {

        static Diagnostics unknown(int responseTextLength) {
            return new Diagnostics(null, null, null, null, null, null, null, responseTextLength);
        }
    }

    /**
     * 从模型输出中提取 JSON：
     * 1. 直接解析整个文本
     * 2. 剥掉 markdown 代码块围栏后解析
     * 3. 截取第一个 '{' 与最后一个 '}' 之间（或 '[' ']'）的内容再解析
     */
    static JsonNode extractJson(JsonMapper jsonMapper, String text) {
        return extractJson(jsonMapper, text, Diagnostics.unknown(text.length()));
    }

    private static JsonNode extractJson(JsonMapper jsonMapper, String text, Diagnostics diagnostics) {
        String candidate = stripMarkdownFence(text);
        try {
            return jsonMapper.readTree(candidate);
        } catch (Exception directParseFailed) {
            String inner = cutBetween(candidate, '{', '}');
            if (inner == null) {
                inner = cutBetween(candidate, '[', ']');
            }
            if (inner == null) {
                logJsonParseFailure(diagnostics, "direct", directParseFailed);
                throw new AiServiceException(AiErrorType.JSON_PARSE, "AI返回内容无法解析为JSON",
                        directParseFailed);
            }
            try {
                return jsonMapper.readTree(inner);
            } catch (Exception innerParseFailed) {
                logJsonParseFailure(diagnostics, "candidate", innerParseFailed);
                throw new AiServiceException(AiErrorType.JSON_PARSE, "AI返回内容无法解析为JSON",
                        innerParseFailed);
            }
        }
    }

    /**
     * 从 ChatResponse 组装统一调用结果：文本提取 + JSON 解析 + 元数据（模型 / Token）映射。
     * 空响应、JSON 解析失败等异常照常抛出，绝不构造虚假的成功结果。
     *
     * 元数据提取先于内容解析：即使内容解析失败，也尽量在异常中保留已获取的模型/Token。
     * Token 空值语义：
     * 1. usage 为 null 或 {@link EmptyUsage}（Spring AI 对"无用量信息"的占位实现，各取值恒为 0）时，
     *    三项 Token 一律为 null——未知不以 0 冒充；
     * 2. 其余情况取 Spring AI 聚合后的数值并透传，总 Token 按 {@link AiCallResult#resolveTotalTokens}
     *    的统一规则取值（上游提供则保留，未提供且输入输出均已知则求和，否则为 null）。
     */
    static AiCallResult toResult(JsonMapper jsonMapper, ChatResponse response, String provider) {
        return toResult(jsonMapper, response, provider, null);
    }

    static AiCallResult toResult(JsonMapper jsonMapper, ChatResponse response, String provider,
                                 String requestModel) {
        String model = null;
        Usage usage = null;
        if (response != null && response.getMetadata() != null) {
            model = blankToNull(response.getMetadata().getModel());
            usage = response.getMetadata().getUsage();
        }
        boolean usageAvailable = usage != null && !(usage instanceof EmptyUsage);
        Integer promptTokens = usageAvailable ? usage.getPromptTokens() : null;
        Integer completionTokens = usageAvailable ? usage.getCompletionTokens() : null;
        Integer totalTokens = usageAvailable
                ? AiCallResult.resolveTotalTokens(usage.getTotalTokens(), promptTokens, completionTokens)
                : null;

        String text;
        try {
            text = extractText(response);
        } catch (AiServiceException e) {
            throw e.withMetadata(provider, model, promptTokens, completionTokens, totalTokens);
        }

        Diagnostics diagnostics = new Diagnostics(
                provider,
                blankToNull(requestModel),
                model,
                extractFinishReason(response),
                promptTokens,
                completionTokens,
                totalTokens,
                text.length());
        try {
            JsonNode content = extractJson(jsonMapper, text, diagnostics);
            return AiCallResult.of(content, provider, blankToNull(requestModel), model,
                    promptTokens, completionTokens, totalTokens);
        } catch (AiServiceException e) {
            // JSON 解析失败：保留已取得的元数据后原样传播
            throw e.withMetadata(provider, model, promptTokens, completionTokens, totalTokens);
        }
    }

    /**
     * 从真实 ChatResponse 的 Generation 元数据读取 finishReason。
     * 任一层为 null 时返回 null，不构造业务结论。
     */
    private static String extractFinishReason(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getMetadata() == null) {
            return null;
        }
        try {
            return blankToNull(response.getResult().getMetadata().getFinishReason());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * JSON 解析失败的安全诊断日志：只输出元数据与异常位置，不输出响应正文、Prompt、异常消息全文。
     */
    private static void logJsonParseFailure(Diagnostics diagnostics, String stage, Exception cause) {
        log.warn("AI JSON解析失败：provider={}，requestModel={}，responseModel={}，finishReason={}，"
                        + "promptTokens={}，completionTokens={}，totalTokens={}，responseTextLength={}，"
                        + "stage={}，causeType={}，line={}，column={}",
                unknownIfBlank(diagnostics.provider()),
                unknownIfBlank(diagnostics.requestModel()),
                unknownIfBlank(diagnostics.responseModel()),
                unknownIfBlank(diagnostics.finishReason()),
                unknownIfNull(diagnostics.promptTokens()),
                unknownIfNull(diagnostics.completionTokens()),
                unknownIfNull(diagnostics.totalTokens()),
                diagnostics.responseTextLength(),
                stage,
                cause == null ? "unknown" : cause.getClass().getSimpleName(),
                locationValue(cause, true),
                locationValue(cause, false));
    }

    private static String unknownIfBlank(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }

    private static Object unknownIfNull(Object value) {
        return value == null ? "unknown" : value;
    }

    private static Object locationValue(Exception cause, boolean line) {
        if (cause instanceof JacksonException jacksonException && jacksonException.getLocation() != null) {
            return line
                    ? jacksonException.getLocation().getLineNr()
                    : jacksonException.getLocation().getColumnNr();
        }
        return "unknown";
    }

    /**
     * Spring AI 的 DeepSeek 实现会在模型名缺失时填充空串，统一视为未知（null）。
     */
    private static String blankToNull(String model) {
        return model == null || model.isBlank() ? null : model;
    }

    static String rootMessage(Throwable e) {
        Throwable current = e;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        if (message == null || message.isBlank()) {
            message = current.getClass().getSimpleName();
        }
        return message;
    }

    private static String stripMarkdownFence(String text) {
        String stripped = text;
        if (stripped.startsWith("```")) {
            int firstNewline = stripped.indexOf('\n');
            if (firstNewline >= 0) {
                stripped = stripped.substring(firstNewline + 1);
            }
            if (stripped.endsWith("```")) {
                stripped = stripped.substring(0, stripped.length() - 3);
            }
        }
        return stripped.trim();
    }

    private static String cutBetween(String text, char open, char close) {
        int start = text.indexOf(open);
        int end = text.lastIndexOf(close);
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

}
