package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.InterviewEvaluationAiService;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.EvaluationRequestInput;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.interview.InterviewAiService;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnalysisPromptInput;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnswerAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionGenerationResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionPromptInput;
import com.aiinterview.aiinterviewsystem.ai.jd.JdAnalysisAiService;
import com.aiinterview.aiinterviewsystem.ai.practice.PracticeAiService;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeQuestionsResult;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeRequestInput;
import com.aiinterview.aiinterviewsystem.ai.evaluate.prompt.EvaluationPrompts;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.interview.prompt.InterviewPrompts;
import com.aiinterview.aiinterviewsystem.ai.practice.prompt.PracticePrompts;
import com.aiinterview.aiinterviewsystem.ai.prompt.AiPrompts;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import com.aiinterview.aiinterviewsystem.ai.provider.MockAiProvider;
import com.aiinterview.aiinterviewsystem.service.interview.skill.ImportanceNormalizer;
import com.aiinterview.aiinterviewsystem.ai.resume.ResumeAnalysisAiService;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MockAiProvider 纯单元测试（不启动 Spring 上下文）：
 * 六类场景固定响应分别经由对应场景 AI Service 完成映射与校验（证明满足现有业务解析要求），
 * 覆盖评估场景 messageId 回填、上下文缺失与未知场景的拒绝行为。
 */
class MockAiProviderTests {

    private MockAiProvider mockAiProvider;

    private JdAnalysisAiService jdService;

    private ResumeAnalysisAiService resumeService;

    private InterviewAiService interviewService;

    private PracticeAiService practiceService;

    private InterviewEvaluationAiService evaluationService;

    @BeforeEach
    void setUp() {
        JsonMapper jsonMapper = new JsonMapper();
        mockAiProvider = new MockAiProvider(jsonMapper);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        jdService = new JdAnalysisAiService(mockAiProvider, jsonMapper, validator, new ImportanceNormalizer());
        resumeService = new ResumeAnalysisAiService(mockAiProvider, jsonMapper, validator);
        interviewService = new InterviewAiService(mockAiProvider, jsonMapper, validator);
        practiceService = new PracticeAiService(mockAiProvider, jsonMapper, validator);
        evaluationService = new InterviewEvaluationAiService(mockAiProvider, jsonMapper, validator);
    }

    @Test
    void jdAnalysisScenario_satisfiesBusinessParsing() {
        JdAnalysisResult result = jdService.analyze("Java后端开发工程师", "JD原文").content();
        assertEquals("Java后端开发工程师", result.getPosition());
        assertEquals("中级", result.getPositionLevel());
        assertEquals(3, result.getSkills().size());
        assertEquals("Java", result.getSkills().get(0).getName());
    }

    @Test
    void resumeAnalysisScenario_satisfiesBusinessParsing() {
        ResumeAnalysisResult result = resumeService.analyze("张三的简历原文").content();
        assertTrue(result.getSummary().contains("Java"));
        assertEquals(4, result.getSkills().size());
        assertEquals("订单系统重构", result.getProjects().get(0).getName());
    }

    @Test
    void questionGenerationScenario_satisfiesBusinessParsing() {
        QuestionGenerationResult result = interviewService.generateQuestion(new QuestionPromptInput()).content();
        assertEquals("Java", result.getCurrentSkill());
        assertEquals("L3", result.getCapabilityLevel());
        assertEquals("PROJECT", result.getQuestionType());
        assertTrue(result.getQuestion().contains("Java并发"));
    }

    @Test
    void answerAnalysisScenario_satisfiesBusinessParsing() {
        AnswerAnalysisResult result = interviewService.analyzeAnswer(new AnalysisPromptInput()).content();
        assertEquals("L2", result.getCapabilityLevel());
        assertEquals("SUFFICIENT", result.getEvidenceSufficiency());
        assertEquals("END", result.getSuggestedNextAction());
        assertNotNull(result.getAnswerSummary());
    }

    @Test
    void practiceScenario_satisfiesBusinessParsing() {
        PracticeQuestionsResult result = practiceService.generate(new PracticeRequestInput()).content();
        assertEquals(3, result.getQuestions().size());
        assertEquals(List.of("CONCEPT", "PRINCIPLE", "SCENARIO"),
                result.getQuestions().stream()
                        .map(PracticeQuestionsResult.PracticeQuestionItem::getQuestionType)
                        .toList());
    }

    @Test
    void evaluationScenario_echoesContextMessageIds() {
        EvaluationRequestInput input = new EvaluationRequestInput();
        input.setPosition("Java后端开发工程师");
        EvaluationRequestInput.AnswerItem first = new EvaluationRequestInput.AnswerItem();
        first.setMessageId(10L);
        first.setSkill("Java");
        EvaluationRequestInput.AnswerItem second = new EvaluationRequestInput.AnswerItem();
        second.setMessageId(20L);
        second.setSkill("MySQL");
        input.setAnswers(List.of(first, second));

        ComprehensiveEvaluationResult result = evaluationService.evaluate(input).content();
        assertEquals(List.of(10L, 20L), result.getAnswerScores().stream()
                .map(ComprehensiveEvaluationResult.AnswerScoreItem::getMessageId)
                .toList());
        // jakarta 校验通过即结构合法：五维度与总体字段齐备
        assertNotNull(result.getDimensionScores().getTechnicalDepth());
        assertNotNull(result.getDimensionScores().getJdFit());
        assertNotNull(result.getOverallComment());
    }

    @Test
    void evaluationScenario_withoutAnswersContext_rejected() {
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> evaluationService.evaluate(new EvaluationRequestInput()));
        assertTrue(e.getMessage().contains("answers"), "缺 answers 上下文必须被拒绝");
    }

    @Test
    void unknownPrompt_rejected() {
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> mockAiProvider.callForJson("完全陌生的提示词", "任意内容"));
        assertTrue(e.getMessage().contains("无法识别"), "未知场景必须被拒绝");
        assertEquals(AiErrorType.PROVIDER_CONFIG, e.getErrorType(), "未知场景按配置类错误分类");
        assertTrue(e.isAttempted(), "Provider 拒绝发生在调用尝试内");
        assertEquals("mock", e.getProvider(), "失败异常应携带 Provider 标识");
    }

    @Test
    void resultCarriesMockProviderId_withUnknownMetadataNull() {
        // Mock 不调用真实模型：provider 恒为 mock，model 与 Token 均为 null，不伪造真实模型名或消耗
        AiCallResult result = mockAiProvider.callForJson("你是AI面试官助手：解析岗位 JD", "任意JD内容");
        assertEquals("mock", result.getProvider());
        assertNull(result.getModel());
        assertNull(result.getPromptTokens());
        assertNull(result.getCompletionTokens());
        assertNull(result.getTotalTokens());
        assertEquals("Java后端开发工程师", result.getContent().path("position").asText());
    }

    @Test
    void threeArgCall_delegatesToTwoArg_andKeepsFixedResponse() {
        // Mock 不支持请求级 maxTokens：default 三参数方法必须委托两参数实现，响应与元数据完全不变
        AiCallResult result = mockAiProvider.callForJson(
                "你是AI面试官助手：解析岗位 JD", "任意JD内容", new AiRequestOptions(32768));

        assertEquals("mock", result.getProvider());
        assertNull(result.getModel(), "Mock 不伪造模型名，maxTokens 不改变元数据语义");
        assertNull(result.getCompletionTokens());
        assertEquals("Java后端开发工程师", result.getContent().path("position").asText());
    }

    @Test
    void threeArgCall_unknownScenario_stillRejected() {
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> mockAiProvider.callForJson("完全陌生的提示词", "任意内容", new AiRequestOptions(32768)));

        assertTrue(e.getMessage().contains("无法识别"));
        assertEquals(AiErrorType.PROVIDER_CONFIG, e.getErrorType());
        assertEquals("mock", e.getProvider());
    }

    @Test
    void scenarioKeywords_matchExactlyTheirOwnPrompts() {
        // 每个场景关键词必须命中且仅命中其对应 Prompt，防止 Prompt 文本更新后场景识别漂移
        Map<String, String> keywordToPrompt = Map.of(
                "面试辅导教练", PracticePrompts.PRACTICE_SYSTEM,
                "综合评分", EvaluationPrompts.EVALUATION_SYSTEM,
                "对当前问题的回答", InterviewPrompts.ANSWER_ANALYSIS_SYSTEM,
                "下一个面试问题", InterviewPrompts.QUESTION_GENERATION_SYSTEM,
                "解析候选人简历", AiPrompts.RESUME_ANALYSIS_SYSTEM,
                "解析岗位 JD", AiPrompts.JD_ANALYSIS_SYSTEM);
        List<String> allPrompts = List.of(
                AiPrompts.JD_ANALYSIS_SYSTEM,
                AiPrompts.RESUME_ANALYSIS_SYSTEM,
                InterviewPrompts.QUESTION_GENERATION_SYSTEM,
                InterviewPrompts.ANSWER_ANALYSIS_SYSTEM,
                EvaluationPrompts.EVALUATION_SYSTEM,
                PracticePrompts.PRACTICE_SYSTEM);
        keywordToPrompt.forEach((keyword, ownPrompt) -> {
            assertTrue(ownPrompt.contains(keyword), "关键词未出现在自身 Prompt 中：" + keyword);
            for (String otherPrompt : allPrompts) {
                if (!otherPrompt.equals(ownPrompt)) {
                    assertFalse(otherPrompt.contains(keyword), "关键词与其他 Prompt 冲突：" + keyword);
                }
            }
        });
    }

}
