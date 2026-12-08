package com.aiinterview.aiinterviewsystem;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.jd.JdAnalysisAiService;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.service.interview.skill.ImportanceNormalizer;
import jakarta.validation.Validation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JD 解析期的重要程度归一化测试（U 层，不启动 Spring、不连数据库）。
 *
 * 锁定 T-12 / T-13 的"解析期"入口：归一化必须发生在 Bean Validation <b>之前</b>，
 * 未知/null/英文重要程度降级为"中"并逐条告警，而不是被 @NotBlank 直接拒绝；
 * 同时锁定"其他字段校验不得因此放宽"（position / skills / skill.name 仍严格校验）。
 */
class JdAnalysisImportanceNormalizationTests {

    private final JsonMapper jsonMapper = new JsonMapper();

    private ListAppender<ILoggingEvent> logAppender;

    private Logger normalizerLogger;

    @BeforeEach
    void attachLogAppender() {
        normalizerLogger = (Logger) LoggerFactory.getLogger(ImportanceNormalizer.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        normalizerLogger.addAppender(logAppender);
    }

    @AfterEach
    void detachLogAppender() {
        normalizerLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    private JdAnalysisAiService serviceReturning(String json) {
        AiProvider provider = new AiProvider() {
            @Override
            public AiCallResult callForJson(String systemPrompt, String userContent) {
                try {
                    return AiCallResult.of(jsonMapper.readTree(json), "test");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }

            @Override
            public String providerName() {
                return "test";
            }
        };
        return new JdAnalysisAiService(provider, jsonMapper,
                Validation.buildDefaultValidatorFactory().getValidator(), new ImportanceNormalizer());
    }

    private String jdJson(String importanceJson) {
        return """
                {"position":"Java后端开发工程师","positionLevel":"中级",
                 "skills":[{"name":"Redis","importance":%s}],
                 "requirements":[],"testDirections":[]}
                """.formatted(importanceJson);
    }

    private List<String> warnMessages() {
        return logAppender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    @Test
    void unknownImportanceDegradedToMediumBeforeValidation() {
        JdAnalysisResult result = serviceReturning(jdJson("\"很高\"")).analyze("JD标题", "JD原文").content();

        assertEquals("中", result.getSkills().get(0).getImportance(), "未知值必须降级为中并落库");
        assertEquals(1, warnMessages().size(), "降级必须产生一条 WARN：" + warnMessages());
        assertTrue(warnMessages().get(0).contains("Redis"));
    }

    @Test
    void nullImportanceDegradedInsteadOfRejected() {
        JdAnalysisResult result = serviceReturning(jdJson("null")).analyze("JD标题", "JD原文").content();

        assertEquals("中", result.getSkills().get(0).getImportance(),
                "null 重要程度必须降级为中，不得因 @NotBlank 直接拒绝");
        assertEquals(1, warnMessages().size());
    }

    @Test
    void englishImportanceDegradedToMedium() {
        JdAnalysisResult result = serviceReturning(jdJson("\"high\"")).analyze("JD标题", "JD原文").content();

        assertEquals("中", result.getSkills().get(0).getImportance(), "英文等级默认不支持");
        assertEquals(1, warnMessages().size());
    }

    @Test
    void whitelistedAnnotatedImportanceNormalizedToBaseValue() {
        JdAnalysisResult result = serviceReturning(jdJson("\"高（核心）\"")).analyze("JD标题", "JD原文").content();

        assertEquals("高", result.getSkills().get(0).getImportance(), "白名单内的注解形态应归一为基准词");
        assertTrue(warnMessages().isEmpty(), "合法值不应告警：" + warnMessages());
    }

    @Test
    void otherFieldValidationNotRelaxed_missingPositionRejected() {
        String json = """
                {"skills":[{"name":"Redis","importance":"高"}],"requirements":[],"testDirections":[]}
                """;

        AiServiceException e = assertThrows(AiServiceException.class,
                () -> serviceReturning(json).analyze("JD标题", "JD原文"));

        assertTrue(e.getMessage().contains("缺少必要字段"), "message=" + e.getMessage());
        assertTrue(e.getMessage().contains("position"), "message=" + e.getMessage());
    }

    @Test
    void otherFieldValidationNotRelaxed_emptySkillsRejected() {
        String json = """
                {"position":"Java后端开发工程师","skills":[],"requirements":[],"testDirections":[]}
                """;

        AiServiceException e = assertThrows(AiServiceException.class,
                () -> serviceReturning(json).analyze("JD标题", "JD原文"));

        assertTrue(e.getMessage().contains("缺少必要字段"), "message=" + e.getMessage());
    }

    @Test
    void otherFieldValidationNotRelaxed_blankSkillNameRejected() {
        String json = """
                {"position":"Java后端开发工程师",
                 "skills":[{"name":"  ","importance":"高"}],
                 "requirements":[],"testDirections":[]}
                """;

        AiServiceException e = assertThrows(AiServiceException.class,
                () -> serviceReturning(json).analyze("JD标题", "JD原文"));

        assertTrue(e.getMessage().contains("缺少必要字段"), "message=" + e.getMessage());
        assertTrue(e.getMessage().contains("skill.name"), "message=" + e.getMessage());
    }

}
