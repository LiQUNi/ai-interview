package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.provider.DeepSeekAiProvider;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.interview.InterviewAiService;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnalysisPromptInput;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnswerAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionGenerationResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionPromptInput;
import com.aiinterview.aiinterviewsystem.support.FakeChatModel;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.model.deepseek.autoconfigure.DeepSeekConnectionProperties;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 面试问题生成归一化纯单元测试（不启动 Spring 上下文）：
 * 覆盖五种合法 questionType、中文别名、token+中文后缀、大小写与首尾空格变体，
 * 以及未知值 / 空值的拒绝行为。
 */
class InterviewAiServiceTests {

    private FakeChatModel fakeChatModel;

    private InterviewAiService interviewAiService;

    @BeforeEach
    void setUp() {
        fakeChatModel = new FakeChatModel();
        DeepSeekConnectionProperties connectionProperties = new DeepSeekConnectionProperties();
        connectionProperties.setApiKey("test-key");
        DeepSeekAiProvider aiProvider = new DeepSeekAiProvider(fakeChatModel, new JsonMapper(),
                connectionProperties, disabledBudgetService());
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        interviewAiService = new InterviewAiService(aiProvider, new JsonMapper(), validator);
    }

    private QuestionGenerationResult generate(String questionJson) {
        fakeChatModel.respondWith(questionJson);
        return interviewAiService.generateQuestion(new QuestionPromptInput()).content();
    }

    private String questionJson(String questionTypeValue) {
        return "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L3\","
                + "\"question\":\"请介绍Java内存模型\",\"questionType\":\"" + questionTypeValue
                + "\",\"reason\":\"考察基础\"}";
    }

    /**
     * 预算功能默认关闭的实例：保持本测试类只验证 Prompt/解析行为，不引入计数副作用。
     */
    private com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService disabledBudgetService() {
        return new com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService(
                new com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetProperties());
    }

    @Test
    void legalQuestionTypes_allAccepted() {
        for (String token : List.of("CONCEPT", "PRINCIPLE", "PROJECT", "SCENARIO", "DEPTH")) {
            QuestionGenerationResult result = generate(questionJson(token));
            assertEquals(token, result.getQuestionType(), "合法枚举应原样通过：" + token);
        }
    }

    @Test
    void chineseAliases_mappedToTokens() {
        Map<String, String> cases = Map.of(
                "概念", "CONCEPT",
                "原理", "PRINCIPLE",
                "项目", "PROJECT",
                "项目实践", "PROJECT",
                "场景", "SCENARIO",
                "场景解决", "SCENARIO",
                "深度", "DEPTH",
                "深度高阶", "DEPTH");
        cases.forEach((raw, expected) -> {
            QuestionGenerationResult result = generate(questionJson(raw));
            assertEquals(expected, result.getQuestionType(), "中文别名应映射：" + raw);
        });
    }

    @Test
    void mixedTokenSuffixAndCaseVariants_mapped() {
        Map<String, String> cases = Map.of(
                "PROJECT项目实践", "PROJECT",
                "project", "PROJECT",
                " Project ", "PROJECT",
                "concept概念", "CONCEPT",
                "PRINCIPLE 原理", "PRINCIPLE");
        cases.forEach((raw, expected) -> {
            QuestionGenerationResult result = generate(questionJson(raw));
            assertEquals(expected, result.getQuestionType(), "混合变体应归一：" + raw);
        });
    }

    @Test
    void unknownQuestionType_rejected() {
        for (String raw : List.of("行为面试", "CODING", "深度广度", "PROJECT行为面试")) {
            AiServiceException e = assertThrows(AiServiceException.class,
                    () -> generate(questionJson(raw)), "无法识别值必须被拒绝：" + raw);
            assertTrue(e.getMessage().contains("questionType不合法"), "raw=" + raw);
        }
    }

    @Test
    void blankOrMissingQuestionType_rejected() {
        // 空串同时违反 @NotBlank 与 @Pattern（同一 propertyPath 的违规顺序不确定），
        // 只断言稳定的字段名；缺字段（null）仅违反 @NotBlank，可精确断言。
        AiServiceException blank = assertThrows(AiServiceException.class,
                () -> generate(questionJson("")));
        assertTrue(blank.getMessage().contains("questionType"), "空串必须被 questionType 校验拒绝");

        AiServiceException missing = assertThrows(AiServiceException.class,
                () -> generate("{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L3\","
                        + "\"question\":\"请介绍Java内存模型\",\"reason\":\"考察基础\"}"));
        assertTrue(missing.getMessage().contains("questionType不能为空"));
    }

    // ==================== 回答分析枚举归一化 ====================

    private AnswerAnalysisResult analyze(String analysisJson) {
        fakeChatModel.respondWith(analysisJson);
        return interviewAiService.analyzeAnswer(new AnalysisPromptInput()).content();
    }

    /** 构造除目标字段外全部合法的回答分析 JSON。 */
    private String analysisJson(String capabilityLevel, String evidenceSufficiency, String suggestedNextAction) {
        return "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"" + capabilityLevel + "\","
                + "\"answerSummary\":\"回答摘要\",\"evidence\":[\"证据\"],"
                + "\"evidenceSufficiency\":\"" + evidenceSufficiency + "\","
                + "\"strengths\":[\"亮点\"],\"gaps\":[\"缺口\"],"
                + "\"suggestedNextAction\":\"" + suggestedNextAction + "\","
                + "\"followUpDirection\":\"方向\",\"nextSkill\":null,\"nextLevel\":null}";
    }

    @Test
    void analysisCapabilityLevels_allAccepted() {
        for (String level : List.of("L1", "L2", "L3", "L4", "L5")) {
            AnswerAnalysisResult result = analyze(analysisJson(level, "INSUFFICIENT", "FOLLOW_UP"));
            assertEquals(level, result.getCapabilityLevel(), "合法等级应原样通过：" + level);
        }
    }

    @Test
    void analysisCapabilityLevelVariants_normalized() {
        Map<String, String> cases = Map.of(
                "l2", "L2",
                " L3 ", "L3",
                "L2原理", "L2",
                "原理", "L2",
                "L4 场景解决", "L4");
        cases.forEach((raw, expected) -> {
            AnswerAnalysisResult result = analyze(analysisJson(raw, "INSUFFICIENT", "FOLLOW_UP"));
            assertEquals(expected, result.getCapabilityLevel(), "等级变体应归一：" + raw);
        });
    }

    @Test
    void analysisCapabilityLevelUnknown_rejected() {
        for (String raw : List.of("L9", "中级", "L3概念", "L2X")) {
            AiServiceException e = assertThrows(AiServiceException.class,
                    () -> analyze(analysisJson(raw, "INSUFFICIENT", "FOLLOW_UP")),
                    "无法识别等级必须被拒绝：" + raw);
            assertTrue(e.getMessage().contains("capabilityLevel必须是L1-L5"), "raw=" + raw);
        }
    }

    @Test
    void analysisEvidenceSufficiency_normalized() {
        Map<String, String> cases = Map.of(
                "部分充分", "PARTIAL",
                "insufficient", "INSUFFICIENT",
                "证据不足", "INSUFFICIENT",
                "SUFFICIENT证据充分", "SUFFICIENT");
        cases.forEach((raw, expected) -> {
            AnswerAnalysisResult result = analyze(analysisJson("L2", raw, "FOLLOW_UP"));
            assertEquals(expected, result.getEvidenceSufficiency(), "证据充分性变体应归一：" + raw);
        });
    }

    @Test
    void analysisEvidenceSufficiencyUnknown_rejected() {
        for (String raw : List.of("MEDIUM", "PARTIAL证据不足")) {
            AiServiceException e = assertThrows(AiServiceException.class,
                    () -> analyze(analysisJson("L2", raw, "FOLLOW_UP")),
                    "无法识别证据充分性必须被拒绝：" + raw);
            assertTrue(e.getMessage().contains("evidenceSufficiency不合法"), "raw=" + raw);
        }
    }

    @Test
    void analysisSuggestedNextAction_normalized() {
        Map<String, String> cases = Map.of(
                "follow_up", "FOLLOW_UP",
                "切换技能", "SWITCH",
                "END结束面试", "END");
        cases.forEach((raw, expected) -> {
            AnswerAnalysisResult result = analyze(analysisJson("L2", "INSUFFICIENT", raw));
            assertEquals(expected, result.getSuggestedNextAction(), "下一步动作变体应归一：" + raw);
        });
    }

    @Test
    void analysisSuggestedNextActionUnknown_rejected() {
        for (String raw : List.of("STOP", "SWITCH结束")) {
            AiServiceException e = assertThrows(AiServiceException.class,
                    () -> analyze(analysisJson("L2", "INSUFFICIENT", raw)),
                    "无法识别下一步动作必须被拒绝：" + raw);
            assertTrue(e.getMessage().contains("suggestedNextAction不合法"), "raw=" + raw);
        }
    }

    @Test
    void analysisMissingLists_normalizedToEmpty() {
        // 缺 evidence/strengths/gaps 数组 → 归一化补空列表（保留既有行为）
        String json = "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"answerSummary\":\"回答摘要\",\"evidenceSufficiency\":\"INSUFFICIENT\","
                + "\"suggestedNextAction\":\"FOLLOW_UP\","
                + "\"followUpDirection\":\"方向\",\"nextSkill\":null,\"nextLevel\":null}";
        AnswerAnalysisResult result = analyze(json);
        assertEquals(List.of(), result.getEvidence());
        assertTrue(result.getStrengths().isEmpty());
        assertTrue(result.getGaps().isEmpty());
    }

    // ==================== 证据规范化与充分性降级（审计 F-04） ====================

    /** 构造指定 evidence 数组字面量与充分性的分析 JSON；其余字段固定合法。 */
    private String analysisJsonWithEvidence(String evidenceArrayLiteral, String evidenceSufficiency) {
        return "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"answerSummary\":\"回答摘要\",\"evidence\":" + evidenceArrayLiteral + ","
                + "\"evidenceSufficiency\":\"" + evidenceSufficiency + "\","
                + "\"strengths\":[],\"gaps\":[],"
                + "\"suggestedNextAction\":\"END\","
                + "\"followUpDirection\":null,\"nextSkill\":null,\"nextLevel\":null}";
    }

    @Test
    void analysisSufficientWithEmptyEvidence_degradedToInsufficient() {
        // 审计 F-04 目标行为：SUFFICIENT 与空证据不再共存，后端确定性降级为 INSUFFICIENT。
        // 原用例名 analysisSufficientWithEmptyEvidence_currentlyAccepted 锁定的是旧缺陷，已按新规则改写。
        String json = "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"answerSummary\":\"回答摘要\",\"evidence\":[],"
                + "\"evidenceSufficiency\":\"SUFFICIENT\","
                + "\"strengths\":[],\"gaps\":[],"
                + "\"suggestedNextAction\":\"END\","
                + "\"followUpDirection\":null,\"nextSkill\":null,\"nextLevel\":null}";

        AnswerAnalysisResult result = analyze(json);

        assertEquals("INSUFFICIENT", result.getEvidenceSufficiency());
        assertTrue(result.getEvidence().isEmpty());
        assertEquals("END", result.getSuggestedNextAction(), "降级不得改变动作建议");
    }

    @Test
    void analysisEvidence_normalizedByStripBlankRemovalAndExactDedup() {
        // ["  使用 Redis 缓存  ", "", "使用 Redis 缓存", "通过 Lua 保证原子性", "   "]
        // → ["使用 Redis 缓存", "通过 Lua 保证原子性"]（strip → 去空白 → 完全重复去重，保留首次顺序）
        AnswerAnalysisResult result = analyze(analysisJsonWithEvidence(
                "[\"  使用 Redis 缓存  \", \"\", \"使用 Redis 缓存\", \"通过 Lua 保证原子性\", \"   \"]",
                "SUFFICIENT"));

        assertEquals(List.of("使用 Redis 缓存", "通过 Lua 保证原子性"), result.getEvidence());
        assertEquals("SUFFICIENT", result.getEvidenceSufficiency(), "规范化后证据非空，保留原始充分性");
    }

    @Test
    void analysisEvidence_fullWidthSpaceOnlyTreatedAsBlankAndDegraded() {
        // U+3000 属于 Character.isWhitespace 但不属于 trim() 的裁剪范围：
        // 若用 trim() + isEmpty()，["\u3000"] 会被当成非空证据从而绕开 F-04 降级。
        AnswerAnalysisResult result = analyze(analysisJsonWithEvidence("[\"\u3000\"]", "SUFFICIENT"));

        assertTrue(result.getEvidence().isEmpty(), "全角空格构成的证据必须视为空白");
        assertEquals("INSUFFICIENT", result.getEvidenceSufficiency());
    }

    @Test
    void analysisEvidence_similarButDifferentTextNotMerged() {
        // 只做"完全相同的规范化字符串"去重，含义相近但文字不同的证据不得合并
        AnswerAnalysisResult result = analyze(analysisJsonWithEvidence(
                "[\"使用 Redis 缓存\", \"使用 Redis 做缓存\"]", "SUFFICIENT"));

        assertEquals(List.of("使用 Redis 缓存", "使用 Redis 做缓存"), result.getEvidence());
    }

    @Test
    void analysisEvidence_nullOrMissingOrEmpty_degradedToInsufficient() {
        for (String literal : List.of("null", "[]")) {
            AnswerAnalysisResult result = analyze(analysisJsonWithEvidence(literal, "SUFFICIENT"));
            assertTrue(result.getEvidence().isEmpty(), "空证据应规范化为空列表：" + literal);
            assertEquals("INSUFFICIENT", result.getEvidenceSufficiency(), "空证据必须降级：" + literal);
        }

        // evidence 字段完全缺失
        String missing = "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"answerSummary\":\"回答摘要\",\"evidenceSufficiency\":\"PARTIAL\","
                + "\"suggestedNextAction\":\"END\"}";
        AnswerAnalysisResult result = analyze(missing);
        assertTrue(result.getEvidence().isEmpty());
        assertEquals("INSUFFICIENT", result.getEvidenceSufficiency());
    }

    @Test
    void analysisEmptyEvidence_degradedRegardlessOfOriginalSufficiency() {
        for (String raw : List.of("SUFFICIENT", "PARTIAL", "INSUFFICIENT")) {
            AnswerAnalysisResult result = analyze(analysisJsonWithEvidence("[]", raw));
            assertEquals("INSUFFICIENT", result.getEvidenceSufficiency(),
                    "空证据必须降级为 INSUFFICIENT，模型原始值=" + raw);
        }
    }

    @Test
    void analysisNonEmptyEvidence_preservesOriginalSufficiency() {
        for (String raw : List.of("SUFFICIENT", "PARTIAL", "INSUFFICIENT")) {
            AnswerAnalysisResult result = analyze(analysisJsonWithEvidence("[\"证据\"]", raw));
            assertEquals(raw, result.getEvidenceSufficiency(),
                    "证据非空时必须保留模型原始充分性，原始值=" + raw);
        }
    }

    @Test
    void analysisEvidence_degradationDoesNotAlterOtherFields() {
        // 降级只改 evidenceSufficiency，不得连带改写能力层级、摘要或动作建议
        AnswerAnalysisResult result = analyze(analysisJsonWithEvidence("[]", "SUFFICIENT"));

        assertEquals("INSUFFICIENT", result.getEvidenceSufficiency());
        assertEquals("L2", result.getCapabilityLevel());
        assertEquals("回答摘要", result.getAnswerSummary());
        assertEquals("END", result.getSuggestedNextAction());
    }

    @Test
    void analysisMissingAnswerSummary_rejected() {
        String json = "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"evidence\":[\"证据\"],\"evidenceSufficiency\":\"INSUFFICIENT\","
                + "\"suggestedNextAction\":\"FOLLOW_UP\"}";

        AiServiceException e = assertThrows(AiServiceException.class, () -> analyze(json));

        assertTrue(e.getMessage().contains("缺少必要字段"), "message=" + e.getMessage());
        assertTrue(e.getMessage().contains("answerSummary"), "message=" + e.getMessage());
    }

    @Test
    void analysisLegacyNeedFollowUpFieldIsIgnored() {
        // 第二组 R6：needFollowUp 已从契约中删除；历史 ANALYSIS 记录里可能仍带该字段，
        // 反序列化必须容忍（忽略），且不作为任何决策依据。
        String json = "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"answerSummary\":\"回答摘要\",\"evidence\":[],"
                + "\"evidenceSufficiency\":\"INSUFFICIENT\",\"needFollowUp\":true,"
                + "\"suggestedNextAction\":\"END\"}";

        AnswerAnalysisResult result = analyze(json);

        assertEquals("END", result.getSuggestedNextAction(), "动作只来自 suggestedNextAction");
    }

    @Test
    void analysisMissingSuggestedNextAction_rejected() {
        // 动作字段是唯一来源，缺失必须被拒绝（不能静默回退到某种默认动作）
        String json = "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"answerSummary\":\"回答摘要\",\"evidence\":[],"
                + "\"evidenceSufficiency\":\"INSUFFICIENT\"}";

        AiServiceException e = assertThrows(AiServiceException.class, () -> analyze(json));

        assertTrue(e.getMessage().contains("suggestedNextAction不能为空"), "message=" + e.getMessage());
    }

    @Test
    void target_sufficientWithEmptyEvidence_isDowngradedNotRejected() {
        // 审计 F-04 目标行为：空证据不拒绝整个分析请求，而是确定性降级为 INSUFFICIENT。
        // 原 @Disabled 版本断言"抛异常"，与已确认规则不符，已按降级语义改写并启用。
        String json = "{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"answerSummary\":\"回答摘要\",\"evidence\":[],"
                + "\"evidenceSufficiency\":\"SUFFICIENT\","
                + "\"strengths\":[\"亮点\"],\"gaps\":[],"
                + "\"suggestedNextAction\":\"END\","
                + "\"followUpDirection\":null,\"nextSkill\":null,\"nextLevel\":null}";

        AnswerAnalysisResult result = analyze(json);

        assertEquals("INSUFFICIENT", result.getEvidenceSufficiency());
        assertTrue(result.getEvidence().isEmpty());
    }

    // ==================== 题目一致性判定（阶段 D） ====================

    private com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionConsistencyResult checkConsistency(String json) {
        // 判定调用走独立脚本通道（与出题脚本分开），避免两者互相吃掉响应
        fakeChatModel.respondConsistencyWith(json);
        return interviewAiService.checkQuestionConsistency("Java", "请介绍 Java 的内存模型").content();
    }

    @Test
    void consistencyVerdict_lowercaseAndWhitespaceNormalized() {
        assertEquals("INCONSISTENT",
                checkConsistency("{\"verdict\":\"  inconsistent  \",\"reason\":\"跑题\"}").getVerdict());
    }

    @Test
    void consistencyVerdict_unknownValueRejected() {
        // 三态之外的自由文本一律按结构非法拒绝，不允许"应该差不多"式的放行
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> checkConsistency("{\"verdict\":\"看起来一致\",\"reason\":\"模糊表述\"}"));

        assertTrue(e.getMessage().contains("verdict不合法"), "message=" + e.getMessage());
    }

    @Test
    void consistencyVerdict_blankRejected() {
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> checkConsistency("{\"verdict\":\"\",\"reason\":\"空\"}"));

        // 空值同时违反 @NotBlank 与 @Pattern，两条消息都是合法拒绝理由，只断言字段被拒
        assertTrue(e.getMessage().contains("verdict"), "message=" + e.getMessage());
    }

}
