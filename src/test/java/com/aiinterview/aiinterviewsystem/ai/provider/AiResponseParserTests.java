package com.aiinterview.aiinterviewsystem.ai.provider;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AiResponseParser 的 P0 可观测性测试。
 *
 * <p>只验证本地解析/元数据处理与日志字段，不代表真实 DeepSeek 的 finishReason 行为。
 */
class AiResponseParserTests {

    private final JsonMapper jsonMapper = new JsonMapper();

    private Logger parserLogger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        parserLogger = (Logger) LoggerFactory.getLogger(AiResponseParser.class);
        appender = new ListAppender<>();
        appender.start();
        parserLogger.addAppender(appender);
        parserLogger.setLevel(Level.WARN);
    }

    @AfterEach
    void tearDown() {
        parserLogger.detachAppender(appender);
        appender.stop();
    }

    @Test
    @DisplayName("正常 JSON 响应不受影响，不产生解析失败日志")
    void validJson_parsesWithoutWarning() {
        AiCallResult result = AiResponseParser.toResult(
                jsonMapper, response("{\"ok\":true}", null, null, null), "deepseek", "deepseek-chat");

        assertThat(result.getContent().isObject()).isTrue();
        assertThat(result.getContent().get("ok").asBoolean()).isTrue();
        assertThat(warnMessages()).isEmpty();
    }

    @Test
    @DisplayName("直接解析失败时保留 Jackson cause，并记录 direct 阶段")
    void directParseFailure_keepsCauseAndStage() {
        AiServiceException exception = parseFailure("NOT-JSON", null, null, null, null);

        assertThat(exception.getErrorType()).isEqualTo(AiErrorType.JSON_PARSE);
        assertThat(exception.getMessage()).isEqualTo("AI返回内容无法解析为JSON");
        assertThat(exception.getCause()).isInstanceOf(JacksonException.class);
        assertThat(joinWarnMessages()).contains("stage=direct");
        assertThat(joinWarnMessages()).doesNotContain("stage=candidate");
    }

    @Test
    @DisplayName("候选 JSON 解析失败时保留 Jackson cause，并记录 candidate 阶段")
    void candidateParseFailure_keepsCauseAndStage() {
        AiServiceException exception = parseFailure("{\"a\":1}{\"b\":2}", null, null, null, null);

        assertThat(exception.getErrorType()).isEqualTo(AiErrorType.JSON_PARSE);
        assertThat(exception.getCause()).isInstanceOf(JacksonException.class);
        assertThat(joinWarnMessages()).contains("stage=candidate");
    }

    @Test
    @DisplayName("日志区分请求模型与响应模型，并输出 finishReason 与 Token")
    void diagnostics_includeRequestAndResponseModelsFinishReasonAndTokens() {
        parseFailure(
                "prefix {\"a\":1} }",
                "deepseek-flash",
                "length",
                new DefaultUsage(29408, 8192, 37600),
                "deepseek-chat");

        String message = joinWarnMessages();
        assertThat(message).contains("requestModel=deepseek-chat");
        assertThat(message).contains("responseModel=deepseek-flash");
        assertThat(message).contains("finishReason=length");
        assertThat(message).contains("promptTokens=29408");
        assertThat(message).contains("completionTokens=8192");
        assertThat(message).contains("totalTokens=37600");
        assertThat(message).contains("responseTextLength=");
    }

    @Test
    @DisplayName("finishReason 缺失时不发生 NPE，记录 unknown")
    void finishReasonMissing_isUnknownWithoutNpe() {
        parseFailure("NOT-JSON", null, null, null, null);

        assertThat(joinWarnMessages()).contains("finishReason=unknown");
    }

    @Test
    @DisplayName("usage 元数据缺失时不发生 NPE，Token 记录 unknown")
    void usageMissing_isUnknownWithoutNpe() {
        parseFailure("NOT-JSON", "deepseek-flash", null, null, null);

        String message = joinWarnMessages();
        assertThat(message).contains("promptTokens=unknown");
        assertThat(message).contains("completionTokens=unknown");
        assertThat(message).contains("totalTokens=unknown");
    }

    @Test
    @DisplayName("响应文本为空时按原语义抛出 EMPTY_RESPONSE，不产生 JSON 解析日志")
    void emptyResponse_isEmptyResponseWithoutNpe() {
        assertThatThrownBy(() -> AiResponseParser.toResult(
                jsonMapper, new ChatResponse(List.of()), "deepseek", "deepseek-chat"))
                .isInstanceOf(AiServiceException.class)
                .satisfies(thrown -> assertThat(((AiServiceException) thrown).getErrorType())
                        .isEqualTo(AiErrorType.EMPTY_RESPONSE));

        assertThat(warnMessages()).isEmpty();
    }

    @Test
    @DisplayName("解析失败日志不包含响应正文，也不打印异常链")
    void logDoesNotContainRawResponseText() {
        String rawText = "SENSITIVE_ANSWER_SHOULD_NOT_APPEAR {\"a\":1} }";

        AiServiceException exception = parseFailure(rawText, null, null, null, null);

        assertThat(exception.getMessage()).doesNotContain("SENSITIVE_ANSWER_SHOULD_NOT_APPEAR");
        assertThat(joinWarnMessages()).doesNotContain("SENSITIVE_ANSWER_SHOULD_NOT_APPEAR");
        assertThat(appender.list).allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
    }

    private AiServiceException parseFailure(String text, String responseModel, String finishReason,
                                            Usage usage, String requestModel) {
        return (AiServiceException) org.assertj.core.api.Assertions.catchThrowable(() ->
                AiResponseParser.toResult(
                        jsonMapper,
                        response(text, responseModel, finishReason, usage),
                        "deepseek",
                        requestModel));
    }

    private static ChatResponse response(String text, String model, String finishReason, Usage usage) {
        ChatGenerationMetadata generationMetadata = finishReason == null
                ? ChatGenerationMetadata.NULL
                : ChatGenerationMetadata.builder().finishReason(finishReason).build();
        Generation generation = new Generation(new AssistantMessage(text), generationMetadata);

        ChatResponseMetadata.Builder metadataBuilder = ChatResponseMetadata.builder();
        if (model != null) {
            metadataBuilder.model(model);
        }
        if (usage != null) {
            metadataBuilder.usage(usage);
        }
        return new ChatResponse(List.of(generation), metadataBuilder.build());
    }

    private List<String> warnMessages() {
        return appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private String joinWarnMessages() {
        return String.join("\n", warnMessages());
    }
}
