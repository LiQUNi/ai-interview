package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.InterviewEvaluationAiService;
import com.aiinterview.aiinterviewsystem.ai.evaluate.prompt.EvaluationPrompts;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.service.evaluate.EvaluationAssembler;
import com.aiinterview.aiinterviewsystem.service.evaluate.EvaluationAssembly;
import com.aiinterview.aiinterviewsystem.service.evaluate.EvaluationValidator;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialCollector;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 报告评分阶段逐题上下文隔离测试（审计 F-08）。
 *
 * <p>整场仍为一次 AI 调用（不拆分），修复点在两处：
 * <ol>
 *   <li>数据层：每道题的 {@code jdSkillRequirement} 必须按技能身份裁剪，
 *       不得把全部岗位要求拼进每一道题，也不得在无匹配时回退为全部要求；</li>
 *   <li>Prompt 层：明确根级 {@code jdRequirements} 只能用于整体维度评价与 overallComment，
 *       单题评分只能使用该题自己的 {@code jdSkillRequirement} / {@code relatedResumeEvidence}。</li>
 * </ol>
 *
 * <p>本类断言的是<b>真实发送给模型的请求载荷</b>（由 {@link CapturingAiProvider} 捕获
 * {@code InterviewEvaluationAiService} 实际交给 Provider 的 userContent），
 * 而不是只断言最终固定 DTO。
 */
class ThirdGroupEvaluationIsolationTests {

    private static final String JD_JSON = """
            {
              "position": "后端开发工程师",
              "skills": [
                {"name": "Java", "importance": "高"},
                {"name": "MySQL", "importance": "中"},
                {"name": "JavaScript", "importance": "低"},
                {"name": "Spring Boot", "importance": "中"}
              ],
              "requirements": [
                "3年以上Java开发经验",
                "熟悉MySQL索引与事务",
                "熟悉JavaScript与前端工程化",
                "熟悉Java并发与MySQL调优",
                "有良好的沟通能力"
              ]
            }
            """;

    private static final String RESUME_JSON = """
            {
              "summary": "后端工程师",
              "skills": ["Java", "MySQL"],
              "projects": [
                {"name": "订单系统重构", "description": "重构核心订单链路",
                 "highlights": ["QPS提升3倍"], "responsibilities": ["设计分库分表方案"],
                 "techStack": ["Java", "MySQL"]}
              ],
              "evidence": [
                {"skill": "Java", "detail": "主导订单系统重构"},
                {"skill": "MySQL", "detail": "完成分库分表改造"}
              ]
            }
            """;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    private final SkillNameNormalizer normalizer = new SkillNameNormalizer();

    private final EvaluationAssembler assembler =
            new EvaluationAssembler(jsonMapper, normalizer, new ProjectMaterialCollector());

    private final CapturingAiProvider provider = new CapturingAiProvider();

    private final InterviewEvaluationAiService aiService =
            new InterviewEvaluationAiService(provider, jsonMapper,
                    Validation.buildDefaultValidatorFactory().getValidator());

    private final EvaluationValidator validator = new EvaluationValidator(normalizer);

    // ==================== 数据层：JD 要求技能级裁剪 ====================

    @Test
    @DisplayName("每道题的 jdSkillRequirement 只包含当前技能的 JD 要求，联合要求整条保留")
    void jdSkillRequirement_scopedPerSkill() {
        JsonNode payload = capturedPayload();

        String javaRequirement = payload.at("/answers/0/jdSkillRequirement").asText();
        assertTrue(javaRequirement.contains("3年以上Java开发经验"), javaRequirement);
        assertTrue(javaRequirement.contains("熟悉Java并发与MySQL调优"),
                "联合要求必须整条保留，不得拆开：" + javaRequirement);
        assertFalse(javaRequirement.contains("熟悉MySQL索引与事务"),
                "Java 题不得看到 MySQL 的专属要求：" + javaRequirement);
        assertFalse(javaRequirement.contains("熟悉JavaScript与前端工程化"),
                "Java 题不得看到 JavaScript 的要求：" + javaRequirement);

        String jsRequirement = payload.at("/answers/1/jdSkillRequirement").asText();
        assertTrue(jsRequirement.contains("熟悉JavaScript与前端工程化"), jsRequirement);
        assertFalse(jsRequirement.contains("3年以上Java开发经验"),
                "JavaScript 题不得看到 Java 的要求（Java ≠ JavaScript）：" + jsRequirement);
    }

    @Test
    @DisplayName("未知技能无匹配时留空，不回退为全部 JD 要求")
    void unknownSkill_noFallbackToAllRequirements() {
        JsonNode payload = capturedPayload();

        String unknownRequirement = payload.at("/answers/2/jdSkillRequirement").asText();
        assertEquals("技能：Kubernetes", unknownRequirement,
                "无匹配技能只保留技能行，不得把全部岗位要求拼回去：" + unknownRequirement);
        assertFalse(unknownRequirement.contains("岗位要求"), unknownRequirement);
    }

    @Test
    @DisplayName("根级 jdRequirements 仍然保留（整场一次调用，供整体维度评价使用）")
    void rootJdRequirementsStillPresent() {
        JsonNode payload = capturedPayload();

        JsonNode rootRequirements = payload.at("/jdRequirements");
        assertTrue(rootRequirements.isArray());
        assertEquals(5, rootRequirements.size(), "根级 JD 要求必须完整保留，用于整体评价");
        assertTrue(payload.at("/answers/0/jdSkillRequirement").asText()
                .contains("熟悉Java并发与MySQL调优"));
    }

    // ==================== 数据层：逐题字段独立 ====================

    @Test
    @DisplayName("每道题的 QUESTION / ANSWER / ANALYSIS 字段保持独立，messageId 不错位")
    void answerItems_areIndependentAndOrdered() {
        JsonNode payload = capturedPayload();
        JsonNode answers = payload.at("/answers");

        assertEquals(3, answers.size());
        assertEquals(101L, answers.get(0).at("/messageId").asLong());
        assertEquals(102L, answers.get(1).at("/messageId").asLong());
        assertEquals(103L, answers.get(2).at("/messageId").asLong());

        assertEquals("Java 问题", answers.get(0).at("/question").asText());
        assertEquals("JavaScript 问题", answers.get(1).at("/question").asText());
        assertEquals("Kubernetes 问题", answers.get(2).at("/question").asText());
        assertEquals("Java 回答", answers.get(0).at("/answer").asText());
        assertEquals("JavaScript 回答", answers.get(1).at("/answer").asText());
        assertEquals("Java 摘要", answers.get(0).at("/answerSummary").asText());
        assertEquals("JavaScript 摘要", answers.get(1).at("/answerSummary").asText());
        assertEquals("Java 证据", answers.get(0).at("/evidence/0").asText());
        assertEquals("JavaScript 证据", answers.get(1).at("/evidence/0").asText());
        assertEquals("Java 缺口", answers.get(0).at("/gaps/0").asText());
    }

    @Test
    @DisplayName("每道题的 relatedResumeEvidence 仍按技能过滤，不跨技能引用")
    void relatedResumeEvidence_stillFilteredBySkill() {
        JsonNode payload = capturedPayload();

        String javaEvidence = payload.at("/answers/0/relatedResumeEvidence").toString();
        assertTrue(javaEvidence.contains("主导订单系统重构"), javaEvidence);
        assertFalse(javaEvidence.contains("完成分库分表改造"),
                "Java 题不得引用 MySQL 的简历证据：" + javaEvidence);

        String unknownEvidence = payload.at("/answers/2/relatedResumeEvidence").toString();
        assertEquals("[]", unknownEvidence, "未知技能没有相关简历证据");

        String jsEvidence = payload.at("/answers/1/relatedResumeEvidence").toString();
        assertEquals("[]", jsEvidence, "JavaScript 题不得引用 Java 的简历证据");
    }

    // ==================== Prompt 层：隔离约束 ====================

    @Test
    @DisplayName("评分 Prompt 明确禁止跨题、跨技能污染单题评分")
    void promptForbidsCrossQuestionPollution() {
        capturedPayload();
        String prompt = provider.lastSystemPrompt;

        assertEquals(EvaluationPrompts.EVALUATION_SYSTEM, prompt, "评分调用必须使用评分系统提示词");
        assertTrue(prompt.contains("逐题隔离"), "Prompt 必须显式写明逐题隔离");
        assertTrue(prompt.contains("不得引用其他题目的回答、分析、证据、评分理由"), prompt);
        assertTrue(prompt.contains("不得使用其他技能的 JD 要求评价当前题"), prompt);
        assertTrue(prompt.contains("不得用整体印象代替当前题目的证据"), prompt);
        assertTrue(prompt.contains("单题评分只能使用该题 answer 内的 jdSkillRequirement"), prompt);
    }

    @Test
    @DisplayName("Prompt 明确根级 jdRequirements 只用于整体评价，且允许整体评价综合全场")
    void promptRestrictsRootJdRequirementsToOverallEvaluation() {
        String prompt = EvaluationPrompts.EVALUATION_SYSTEM;

        assertTrue(prompt.contains("根级 jdRequirements 只能用于 dimensionScores 的整体维度评价与 overallComment"), prompt);
        assertTrue(prompt.contains("不得把根级 jdRequirements 当作某一道题的评分依据"), prompt);
        assertTrue(prompt.contains("整体评价可以综合全场，但不得反向影响单题的 answerScore"), prompt);
    }

    // ==================== 既有校验不被破坏 ====================

    @Test
    @DisplayName("整场评分仍然只发起一次 AI 调用（不拆分逐题调用）")
    void evaluation_remainsSingleCall() {
        capturedPayload();

        assertEquals(1, provider.callCount, "F-08 只修数据边界与 Prompt，不拆分 AI 调用");
    }

    @Test
    @DisplayName("重复 messageId 仍被拒绝")
    void duplicateMessageId_rejected() {
        Set<Long> expected = new LinkedHashSet<>(List.of(101L, 102L, 103L));

        AiServiceException duplicate = assertThrows(AiServiceException.class,
                () -> validator.validateAndNormalize(
                        evaluationResult(List.of(101L, 101L, 103L)), expected, Set.of("Java")));
        assertEquals(AiErrorType.BUSINESS_VALIDATION, duplicate.getErrorType());
        assertTrue(duplicate.getMessage().contains("重复"), duplicate.getMessage());
    }

    @Test
    @DisplayName("缺失 / 虚构 messageId 仍被 EvaluationValidator 拒绝")
    void missingOrUnknownMessageId_rejected() {
        Set<Long> expected = new LinkedHashSet<>(List.of(101L, 102L, 103L));

        AiServiceException missing = assertThrows(AiServiceException.class,
                () -> validator.validateAndNormalize(
                        evaluationResult(List.of(101L, 102L)), expected, Set.of("Java")));
        assertEquals(AiErrorType.BUSINESS_VALIDATION, missing.getErrorType());
        assertTrue(missing.getMessage().contains("缺失"), missing.getMessage());

        AiServiceException unknown = assertThrows(AiServiceException.class,
                () -> validator.validateAndNormalize(
                        evaluationResult(List.of(101L, 102L, 999L)), expected, Set.of("Java")));
        assertEquals(AiErrorType.BUSINESS_VALIDATION, unknown.getErrorType());
        assertTrue(unknown.getMessage().contains("虚构"), unknown.getMessage());
    }

    // ==================== 夹具 ====================

    /** 组装 → 交给真实的评分 AI 服务 → 捕获实际发送给 Provider 的 userContent */
    private JsonNode capturedPayload() {
        EvaluationAssembly assembly = assembler.buildEvaluationInput(
                scoredAnswers(), jdAnalysis(), resumeAnalysis());
        aiService.evaluate(assembly.input());
        return jsonMapper.readTree(provider.lastUserContent);
    }

    private List<EvaluationAssembler.ScoredAnswer> scoredAnswers() {
        return List.of(
                new EvaluationAssembler.ScoredAnswer(101L, "Java", "L3", "PROJECT",
                        "Java 问题", "Java 回答", "Java 摘要", "L3", "SUFFICIENT",
                        List.of("Java 证据"), List.of("Java 亮点"), List.of("Java 缺口")),
                new EvaluationAssembler.ScoredAnswer(102L, "JavaScript", "L2", "PRINCIPLE",
                        "JavaScript 问题", "JavaScript 回答", "JavaScript 摘要", "L2", "PARTIAL",
                        List.of("JavaScript 证据"), List.of("JavaScript 亮点"), List.of("JavaScript 缺口")),
                new EvaluationAssembler.ScoredAnswer(103L, "Kubernetes", "L2", "CONCEPT",
                        "Kubernetes 问题", "Kubernetes 回答", "Kubernetes 摘要", "L1", "INSUFFICIENT",
                        List.of(), List.of(), List.of("Kubernetes 缺口")));
    }

    private JdAnalysisResult jdAnalysis() {
        try {
            return jsonMapper.readValue(JD_JSON, JdAnalysisResult.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private ResumeAnalysisResult resumeAnalysis() {
        try {
            return jsonMapper.readValue(RESUME_JSON, ResumeAnalysisResult.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult
            evaluationResult(List<Long> ids) {
        var result = new com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult();
        List<com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult.AnswerScoreItem>
                scores = new ArrayList<>();
        for (Long id : ids) {
            var item = new com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult
                    .AnswerScoreItem();
            item.setMessageId(id);
            item.setScore(new BigDecimal("6.0"));
            item.setConfidence(new BigDecimal("0.8"));
            item.setReasoning("理由");
            scores.add(item);
        }
        result.setAnswerScores(scores);
        var dims = new com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult
                .DimensionScores();
        dims.setTechnicalDepth(dimension());
        dims.setProblemSolving(dimension());
        dims.setProjectAuthenticity(dimension());
        dims.setCommunication(dimension());
        dims.setJdFit(dimension());
        result.setDimensionScores(dims);
        var jdMatch = new com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult
                .JdMatchItem();
        jdMatch.setScore(new BigDecimal("6.0"));
        result.setJdMatch(jdMatch);
        result.setOverallComment("总体");
        result.setStrengths(List.of("优势"));
        result.setWeaknesses(List.of("不足"));
        result.setSuggestions(List.of("建议"));
        return result;
    }

    private com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult.DimensionItem
            dimension() {
        var item = new com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult
                .DimensionItem();
        item.setScore(new BigDecimal("6.0"));
        item.setExplanation("依据");
        return item;
    }

    /**
     * 捕获型 Provider：记录实际交给模型的 userContent / systemPrompt，
     * 并按 messageId 回填一份合法评分 JSON，使 {@code evaluate} 走完真实解析与校验链路。
     */
    private final class CapturingAiProvider implements AiProvider {

        private String lastUserContent;

        private String lastSystemPrompt;

        private int callCount;

        @Override
        public AiCallResult callForJson(String systemPrompt, String userContent) {
            this.lastSystemPrompt = systemPrompt;
            this.lastUserContent = userContent;
            this.callCount++;
            try {
                JsonNode context = jsonMapper.readTree(userContent);
                List<Map<String, Object>> answerScores = new ArrayList<>();
                for (JsonNode answer : context.path("answers")) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("messageId", answer.path("messageId").asLong());
                    item.put("score", new BigDecimal("6.0"));
                    item.put("confidence", new BigDecimal("0.8"));
                    item.put("reasoning", "理由");
                    answerScores.add(item);
                }
                Map<String, Object> dims = new LinkedHashMap<>();
                for (String key : List.of("technicalDepth", "problemSolving",
                        "projectAuthenticity", "communication", "jdFit")) {
                    Map<String, Object> dim = new LinkedHashMap<>();
                    dim.put("score", new BigDecimal("6.0"));
                    dim.put("explanation", "依据");
                    dims.put(key, dim);
                }
                Map<String, Object> root = new LinkedHashMap<>();
                root.put("answerScores", answerScores);
                root.put("dimensionScores", dims);
                root.put("projectVerifiability", "VERIFIABLE");
                root.put("skillPerformance", List.of());
                root.put("jdMatch", Map.of("score", new BigDecimal("6.0"), "comment", "匹配"));
                root.put("overallComment", "总体");
                root.put("strengths", List.of("优势"));
                root.put("weaknesses", List.of("不足"));
                root.put("suggestions", List.of("建议"));
                return AiCallResult.of(jsonMapper.readTree(jsonMapper.writeValueAsString(root)), "capturing");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public String providerName() {
            return "capturing";
        }

    }

}
