package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.practice.PracticeAiService;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeQuestionsResult;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeRequestInput;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 练习结果结构校验测试（U 层，不启动 Spring、不连数据库）。
 *
 * 锁定 F-13 的结构健壮性：questions 中的 null 元素必须先转为 STRUCTURE_INVALID（而不是 NPE → 500），
 * 参考答案要点先过滤 null/空白再要求至少一条有效要点；同时锁定 title/trainingGoal 长度上限与元数据保留。
 */
class PracticeAiServiceTests {

    private final JsonMapper jsonMapper = new JsonMapper();

    private static final String VALID_JSON = """
            {"questions":[
              {"questionType":"CONCEPT","title":"概念题","questionContent":"解释核心概念","trainingGoal":"掌握概念","referenceAnswerPoints":["要点一","要点二"]},
              {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
              {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
            ]}
            """;

    @Test
    void validResult_passesWithMetadataPreserved() {
        PracticeAiService service = serviceReturning(VALID_JSON);

        PracticeQuestionsResult result = service.generate(new PracticeRequestInput()).content();

        assertEquals(3, result.getQuestions().size());
        assertEquals(List.of("要点一", "要点二"), result.getQuestions().get(0).getReferenceAnswerPoints());
    }

    @Test
    void nullQuestionElement_rejectedAsStructureInvalid_notUnexpected() {
        PracticeAiService service = serviceReturning("""
                {"questions":[null,
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);

        AiServiceException e = assertThrows(AiServiceException.class,
                () -> service.generate(new PracticeRequestInput()));

        assertEquals(AiErrorType.STRUCTURE_INVALID, e.getErrorType(), "null 元素必须归类为结构化错误，不得落到 UNEXPECTED");
        assertTrue(e.getMessage().contains("内容为空"));
        assertTrue(e.isAttempted());
        assertMetadataPreserved(e);
    }

    @Test
    void emptyAnswerPoints_rejectedAsStructureInvalid() {
        assertStructureInvalidForPoints("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"概念题","questionContent":"解释核心概念","trainingGoal":"掌握概念","referenceAnswerPoints":[]},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);
    }

    @Test
    void allBlankAnswerPoints_rejectedAsStructureInvalid() {
        assertStructureInvalidForPoints("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"概念题","questionContent":"解释核心概念","trainingGoal":"掌握概念","referenceAnswerPoints":[null,"   "]},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);
    }

    @Test
    void nullAnswerPoints_rejectedAsStructureInvalid() {
        assertStructureInvalidForPoints("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"概念题","questionContent":"解释核心概念","trainingGoal":"掌握概念"},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);
    }

    @Test
    void pointsWithNullAndBlankAreFiltered_butKeepValidOnes() {
        PracticeAiService service = serviceReturning("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"概念题","questionContent":"解释核心概念","trainingGoal":"掌握概念","referenceAnswerPoints":[null,"事务隔离","  "]},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);

        PracticeQuestionsResult result = service.generate(new PracticeRequestInput()).content();

        assertEquals(List.of("事务隔离"), result.getQuestions().get(0).getReferenceAnswerPoints(),
                "null/空白元素必须被过滤，有效要点必须保留");
    }

    @Test
    void titleAtLimitAccepted_overLimitRejected() {
        PracticeAiService atLimit = serviceReturning(jsonWithTitle("A".repeat(200)));
        assertEquals(200, atLimit.generate(new PracticeRequestInput())
                .content().getQuestions().get(0).getTitle().length(), "200 字符必须通过");

        PracticeAiService overLimit = serviceReturning(jsonWithTitle("A".repeat(201)));
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> overLimit.generate(new PracticeRequestInput()));
        assertEquals(AiErrorType.STRUCTURE_INVALID, e.getErrorType());
        assertTrue(e.getMessage().contains("title"));
        assertMetadataPreserved(e);
    }

    @Test
    void trainingGoalAtLimitAccepted_overLimitRejected() {
        PracticeAiService atLimit = serviceReturning(jsonWithGoal("G".repeat(500)));
        assertEquals(500, atLimit.generate(new PracticeRequestInput())
                .content().getQuestions().get(0).getTrainingGoal().length(), "500 字符必须通过");

        PracticeAiService overLimit = serviceReturning(jsonWithGoal("G".repeat(501)));
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> overLimit.generate(new PracticeRequestInput()));
        assertEquals(AiErrorType.STRUCTURE_INVALID, e.getErrorType());
        assertTrue(e.getMessage().contains("trainingGoal"));
    }

    @Test
    void missingQuestions_rejectedAsStructureInvalid() {
        PracticeAiService service = serviceReturning("{}");
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> service.generate(new PracticeRequestInput()));
        assertEquals(AiErrorType.STRUCTURE_INVALID, e.getErrorType());
    }

    private void assertStructureInvalidForPoints(String json) {
        PracticeAiService service = serviceReturning(json);
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> service.generate(new PracticeRequestInput()));
        assertEquals(AiErrorType.STRUCTURE_INVALID, e.getErrorType(), "无效参考答案要点必须归类为结构化错误");
        assertTrue(e.getMessage().contains("缺少有效参考答案要点"), "失败必须给出可定位信息：" + e.getMessage());
        assertTrue(e.isAttempted());
        assertMetadataPreserved(e);
    }

    private void assertMetadataPreserved(AiServiceException e) {
        assertEquals("deepseek", e.getProvider());
        assertEquals("deepseek-chat", e.getModel());
        assertEquals(100, e.getPromptTokens());
        assertEquals(200, e.getCompletionTokens());
        assertEquals(300, e.getTotalTokens());
    }

    private String jsonWithTitle(String title) {
        return """
                {"questions":[
                  {"questionType":"CONCEPT","title":%s,"questionContent":"解释核心概念","trainingGoal":"掌握概念","referenceAnswerPoints":["要点"]},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """.formatted(jsonMapper.writeValueAsString(title));
    }

    private String jsonWithGoal(String goal) {
        return """
                {"questions":[
                  {"questionType":"CONCEPT","title":"概念题","questionContent":"解释核心概念","trainingGoal":%s,"referenceAnswerPoints":["要点"]},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """.formatted(jsonMapper.writeValueAsString(goal));
    }

    private PracticeAiService serviceReturning(String json) {
        AiProvider provider = new AiProvider() {
            @Override
            public AiCallResult callForJson(String systemPrompt, String userContent) {
                return AiCallResult.of(jsonMapper.readTree(json), "deepseek", "deepseek-chat", 100, 200, 300);
            }

            @Override
            public String providerName() {
                return "deepseek";
            }
        };
        return new PracticeAiService(provider, jsonMapper,
                Validation.buildDefaultValidatorFactory().getValidator());
    }

}
