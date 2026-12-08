package com.aiinterview.aiinterviewsystem.ai.evaluate;

import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.EvaluationRequestInput;
import com.aiinterview.aiinterviewsystem.ai.evaluate.prompt.EvaluationPrompts;
import com.aiinterview.aiinterviewsystem.ai.interview.InterviewAiService;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnalysisPromptInput;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionPromptInput;
import com.aiinterview.aiinterviewsystem.ai.interview.prompt.InterviewPrompts;
import com.aiinterview.aiinterviewsystem.ai.jd.JdAnalysisAiService;
import com.aiinterview.aiinterviewsystem.ai.practice.PracticeAiService;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeRequestInput;
import com.aiinterview.aiinterviewsystem.ai.practice.prompt.PracticePrompts;
import com.aiinterview.aiinterviewsystem.ai.prompt.AiPrompts;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import com.aiinterview.aiinterviewsystem.ai.resume.ResumeAnalysisAiService;
import com.aiinterview.aiinterviewsystem.service.interview.skill.ImportanceNormalizer;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 请求级选项的场景隔离测试（不启动 Spring 上下文，不调用任何真实模型）。
 *
 * <p>用 RecordingAiProvider 记录每次调用的"参数元数"与请求级选项，证明：
 * <ul>
 *   <li>七类场景全部显式携带所属 {@link AiScene}（T2-C 预算计数要求）；</li>
 *   <li>只有整体面试报告生成（EVALUATION）携带 maxTokens；</li>
 *   <li>其余六类场景的 maxTokens 必须为 null，保持原有输出预算语义不变。</li>
 * </ul>
 *
 * <p>本测试只验证调用形状与参数传递，不验证 DeepSeek 服务端对 maxTokens 的接受行为。
 */
class EvaluationRequestOptionsIsolationTests {

    private static final int EXPECTED_EVALUATION_MAX_TOKENS = 32768;

    private RecordingAiProvider provider;

    private InterviewEvaluationAiService evaluationService;

    private JdAnalysisAiService jdService;

    private ResumeAnalysisAiService resumeService;

    private InterviewAiService interviewService;

    private PracticeAiService practiceService;

    @BeforeEach
    void setUp() {
        JsonMapper jsonMapper = new JsonMapper();
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        provider = new RecordingAiProvider(jsonMapper);
        evaluationService = new InterviewEvaluationAiService(provider, jsonMapper, validator);
        jdService = new JdAnalysisAiService(provider, jsonMapper, validator, new ImportanceNormalizer());
        resumeService = new ResumeAnalysisAiService(provider, jsonMapper, validator);
        interviewService = new InterviewAiService(provider, jsonMapper, validator);
        practiceService = new PracticeAiService(provider, jsonMapper, validator);
    }

    @Test
    @DisplayName("EVALUATION 使用三参数方法并携带独立 maxTokens")
    void evaluationUsesRequestLevelMaxTokens() {
        evaluateIgnoringDownstreamFailure();

        assertEquals(1, provider.invocations.size(), "评分场景只应产生一次调用");
        Invocation invocation = provider.invocations.get(0);
        assertEquals(3, invocation.arity(), "EVALUATION 必须走三参数调用");
        assertEquals(EvaluationPrompts.EVALUATION_SYSTEM, invocation.systemPrompt());
        assertEquals(EXPECTED_EVALUATION_MAX_TOKENS, invocation.options().maxTokens().intValue());
    }

    @Test
    @DisplayName("EVALUATION 输出预算常量为 32768")
    void evaluationMaxTokensConstantIsExpectedValue() {
        assertEquals(EXPECTED_EVALUATION_MAX_TOKENS, InterviewEvaluationAiService.EVALUATION_MAX_TOKENS);
    }

    @Test
    @DisplayName("其余六类场景携带场景标识但不携带输出预算")
    void otherSixScenariosCarrySceneWithoutMaxTokens() {
        invokeIgnoringDownstreamFailure(() -> jdService.analyze("Java后端开发工程师", "JD原文"));
        invokeIgnoringDownstreamFailure(() -> resumeService.analyze("简历原文"));
        invokeIgnoringDownstreamFailure(() -> interviewService.generateQuestion(new QuestionPromptInput()));
        invokeIgnoringDownstreamFailure(() -> interviewService.analyzeAnswer(new AnalysisPromptInput()));
        invokeIgnoringDownstreamFailure(() -> interviewService.checkQuestionConsistency("Java", "题目正文"));
        invokeIgnoringDownstreamFailure(() -> practiceService.generate(new PracticeRequestInput()));

        assertEquals(6, provider.invocations.size(), "六类场景各产生一次调用");
        List<String> prompts = new ArrayList<>();
        List<AiScene> scenes = new ArrayList<>();
        for (Invocation invocation : provider.invocations) {
            prompts.add(invocation.systemPrompt());
            assertEquals(3, invocation.arity(), "所有场景必须显式携带场景选项：" + invocation.systemPrompt());
            assertNotNull(invocation.options(), "场景选项不得为空：" + invocation.systemPrompt());
            assertNotNull(invocation.options().scene(), "场景标识不得为空：" + invocation.systemPrompt());
            assertNull(invocation.options().maxTokens(), "非评分场景不得携带输出预算：" + invocation.systemPrompt());
            scenes.add(invocation.options().scene());
        }
        assertEquals(6, scenes.size());
        assertTrue(prompts.contains(AiPrompts.JD_ANALYSIS_SYSTEM));
        assertTrue(prompts.contains(AiPrompts.RESUME_ANALYSIS_SYSTEM));
        assertTrue(prompts.contains(InterviewPrompts.QUESTION_GENERATION_SYSTEM));
        assertTrue(prompts.contains(InterviewPrompts.ANSWER_ANALYSIS_SYSTEM));
        assertTrue(prompts.contains(InterviewPrompts.QUESTION_SKILL_CONSISTENCY_SYSTEM));
        assertTrue(prompts.contains(PracticePrompts.PRACTICE_SYSTEM));
    }

    /**
     * 调用评分服务；下游结构解析/校验失败与"调用形状"无关，这里只关注 Provider 收到的参数。
     */
    private void evaluateIgnoringDownstreamFailure() {
        invokeIgnoringDownstreamFailure(() -> evaluationService.evaluate(new EvaluationRequestInput()));
    }

    private void invokeIgnoringDownstreamFailure(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException expected) {
            // RecordingAiProvider 返回占位 JSON，场景服务会在结构校验阶段失败（AiServiceException 等）；
            // 该失败发生在 Provider 调用之后，不影响对调用参数（元数 / options）的断言
        }
    }

    /**
     * 记录调用参数元数与请求级选项的 AiProvider 替身。
     * 三参数方法<b>覆写</b>而不是委托，以便区分调用方实际走的是哪条路径。
     */
    private static class RecordingAiProvider implements AiProvider {

        private final JsonMapper jsonMapper;

        private final List<Invocation> invocations = new ArrayList<>();

        RecordingAiProvider(JsonMapper jsonMapper) {
            this.jsonMapper = jsonMapper;
        }

        @Override
        public AiCallResult callForJson(String systemPrompt, String userContent) {
            invocations.add(new Invocation(systemPrompt, 2, null));
            return result();
        }

        @Override
        public AiCallResult callForJson(String systemPrompt, String userContent, AiRequestOptions options) {
            invocations.add(new Invocation(systemPrompt, 3, options));
            return result();
        }

        @Override
        public String providerName() {
            return "recording";
        }

        private AiCallResult result() {
            return AiCallResult.of(jsonMapper.readTree("{\"ok\":true}"), "recording");
        }

    }

    private record Invocation(String systemPrompt, int arity, AiRequestOptions options) {
    }

}
