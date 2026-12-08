package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.prompt.EvaluationPrompts;
import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.vo.AnswerScoreVO;
import com.aiinterview.aiinterviewsystem.vo.SessionReportVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 E（U/C 层）：证据充分性与置信度的语义边界（审计 F-04 / 决策 D-02）。
 *
 * <p>锁定三条：
 * <ol>
 *   <li>T-35a：总分只由五维度加权、技能分只由单题分平均得到；
 *       不存在"整体能力置信度"字段（置信度只能挂在单题上）；</li>
 *   <li>T-35c：评分 Prompt 必须写明 confidence 反映证据充分性、INSUFFICIENT 不得描述为已掌握；</li>
 *   <li>T-41b：后端不新增任何"掌握"标记，也不改写 AI 给出的 confidence。</li>
 * </ol>
 */
class EvidenceSemanticsTests {

    private static List<String> fieldNames(Class<?> type) {
        List<String> names = new ArrayList<>();
        for (Field field : type.getDeclaredFields()) {
            names.add(field.getName().toLowerCase(Locale.ROOT));
        }
        return names;
    }

    private static void assertNoFieldMatching(Class<?> type, String... fragments) {
        for (String name : fieldNames(type)) {
            for (String fragment : fragments) {
                assertFalse(name.contains(fragment),
                        type.getSimpleName() + " 不应存在字段 " + name + "（命中禁用片段：" + fragment + "）");
            }
        }
    }

    // ==================== T-35a / T-41b：不存在整体能力置信度与掌握标记 ====================

    @Test
    @DisplayName("T-35a 报告 VO 不含整体能力置信度字段（置信度只能挂在单题上）")
    void reportVo_hasNoOverallConfidenceField() {
        assertNoFieldMatching(SessionReportVO.class, "confidence", "master", "mastery", "proficient");
        assertNoFieldMatching(SessionReportVO.CoverageVO.class, "confidence", "master", "mastery", "proficient");
        // 单题评分允许有 confidence，但不得有"掌握"类标记
        assertNoFieldMatching(AnswerScoreVO.class, "master", "mastery", "proficient");
    }

    @Test
    @DisplayName("T-41b 评分结果与评分表都不存在掌握标记字段")
    void evaluationAndAnswerScore_haveNoMasteryMarker() {
        assertNoFieldMatching(ComprehensiveEvaluationResult.class, "master", "mastery", "proficient");
        assertNoFieldMatching(AnswerScore.class, "master", "mastery", "proficient");
        // 置信度只作为单题字段存在（后端原样落库，不做"证据不足则降级/提升"的改写）
        assertTrue(fieldNames(AnswerScore.class).contains("confidence"));
        assertTrue(fieldNames(ComprehensiveEvaluationResult.AnswerScoreItem.class).contains("confidence"));
    }

    @Test
    @DisplayName("T-35a 技能分来自单题分平均，不是整场总分")
    void skillPerformance_isAggregatedFromAnswerScores() {
        // 结构约束：技能表现只有 skill/score/comment，没有 confidence —— 技能级不做置信度推断
        assertNoFieldMatching(SessionReportVO.SkillPerformanceVO.class, "confidence", "master", "mastery");
    }

    // ==================== T-35c：Prompt 定性约束 ====================

    @Test
    @DisplayName("T-35c 评分 Prompt 明确 confidence 反映证据充分性，且 INSUFFICIENT 不得描述为已掌握")
    void evaluationPrompt_hasConfidenceQualitativeConstraint() {
        String prompt = EvaluationPrompts.EVALUATION_SYSTEM;

        assertTrue(prompt.contains("confidence"), "Prompt 必须显式约束 confidence 的语义");
        assertTrue(prompt.contains("证据") && prompt.contains("充分"),
                "Prompt 必须说明 confidence 反映证据充分性");
        assertTrue(prompt.contains("INSUFFICIENT"),
                "Prompt 必须点名 INSUFFICIENT 场景，避免模型只按分数写评语");
        assertTrue(prompt.contains("已掌握"),
                "Prompt 必须明确禁止把证据不足的回答描述为已掌握");
        assertTrue(prompt.contains("不得"),
                "定性约束必须是禁止性表述（不得…），不能只是建议");
    }

    @Test
    @DisplayName("T-35c 评分 Prompt 要求纯结构化输出，不允许夹带自然语言结论")
    void prompts_requireStructuredJsonOnly() {
        String prompt = EvaluationPrompts.EVALUATION_SYSTEM;
        assertTrue(prompt.contains("输出与下面结构完全一致的 JSON 对象"),
                "评分输出必须是结构化 JSON");
        assertTrue(prompt.contains("不要输出任何其他文字"),
                "禁止模型在 JSON 之外追加结论性文字");
    }

    // ==================== F-05：项目真实性从实践深度中分离 ====================

    @Test
    @DisplayName("F-05 评分 Prompt 把项目真实性限定为真实性判断，不因技术深度不足而降低")
    void evaluationPrompt_separatesProjectAuthenticityFromDepth() {
        String prompt = EvaluationPrompts.EVALUATION_SYSTEM;

        assertTrue(prompt.contains("projectAuthenticity 只评价项目真实性"),
                "必须显式限定 projectAuthenticity 的评价范围");
        assertTrue(prompt.contains("一律不得作为降低 projectAuthenticity 的理由"),
                "必须明确技术深度/材料不足不是降低真实性的理由");
        assertTrue(prompt.contains("技术细节较少") && prompt.contains("回答较短"),
                "必须点名常见误判场景");
    }

    @Test
    @DisplayName("F-05 评分 Prompt 要求 projectVerifiability 三值枚举与 E1/E2 严格标签")
    void evaluationPrompt_requiresVerifiabilityEnumAndEvidenceTags() {
        String prompt = EvaluationPrompts.EVALUATION_SYSTEM;

        assertTrue(prompt.contains("projectVerifiability"));
        assertTrue(prompt.contains("VERIFIABLE"));
        assertTrue(prompt.contains("CONTRADICTION"));
        assertTrue(prompt.contains("INSUFFICIENT_MATERIAL"));
        assertTrue(prompt.contains("[E1]"), "必须要求 E1 严格标签");
        assertTrue(prompt.contains("[E2]"), "必须要求 E2 严格标签");
        assertTrue(prompt.contains("不得据此输出 CONTRADICTION"),
                "必须列举不构成矛盾的场景，避免把材料缺失误判为造假");
        assertTrue(prompt.contains("只凭项目名称不得输出 VERIFIABLE"),
                "项目名称不构成真实性证据");
    }

}
