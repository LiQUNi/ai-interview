package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectAuthenticityPolicy;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialStatus;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 项目真实性确定性策略单元测试（审计 F-05）。
 *
 * <p>逐行覆盖冻结决策表：材料状态 × 可核验性 × 原始分数 × E1/E2 标签，
 * 并锁定两条不变量：强制中性化必须把分数写成 5.0、且 explanation 必须<b>整体替换</b>。
 */
class ProjectAuthenticityPolicyTests {

    private final ProjectAuthenticityPolicy policy = new ProjectAuthenticityPolicy();

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    // ==================== 强制中性化路径 ====================

    @Test
    @DisplayName("NONE + VERIFIABLE → 强制中性 5.0（无材料时不得声称可核验）")
    void noneVerifiable_neutralized() {
        ComprehensiveEvaluationResult result = result("VERIFIABLE", "8.5", "项目细节详实，真实性高");

        policy.apply(result, ProjectMaterialStatus.NONE);

        assertNeutralized(result);
    }

    @Test
    @DisplayName("NO_MATERIAL + VERIFIABLE → 强制中性 5.0")
    void noMaterialVerifiable_neutralized() {
        ComprehensiveEvaluationResult result = result("VERIFIABLE", "9.0", "项目真实");

        policy.apply(result, ProjectMaterialStatus.NO_MATERIAL);

        assertNeutralized(result);
    }

    @Test
    @DisplayName("NONE / NO_MATERIAL + 非 CONTRADICTION 的任意 verdict → 强制中性 5.0")
    void noMaterialNonContradiction_alwaysNeutralized() {
        for (ProjectMaterialStatus status : new ProjectMaterialStatus[]{
                ProjectMaterialStatus.NONE, ProjectMaterialStatus.NO_MATERIAL}) {
            ComprehensiveEvaluationResult result = result("INSUFFICIENT_MATERIAL", "2.0", "材料不足所以给低分");
            policy.apply(result, status);
            assertNeutralized(result);
        }
    }

    @Test
    @DisplayName("INSUFFICIENT_MATERIAL + 任意材料状态 → 强制中性 5.0（有材料也一样）")
    void insufficientMaterial_neutralizedRegardlessOfStatus() {
        for (ProjectMaterialStatus status : ProjectMaterialStatus.values()) {
            ComprehensiveEvaluationResult result = result("INSUFFICIENT_MATERIAL", "3.0", "无法核验");
            policy.apply(result, status);
            assertNeutralized(result);
        }
    }

    @Test
    @DisplayName("verdict 缺失（null）→ 按 INSUFFICIENT_MATERIAL 处理，强制中性 5.0")
    void nullVerdict_neutralized() {
        ComprehensiveEvaluationResult result = result(null, "7.0", "真实性良好");

        policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL);

        assertNeutralized(result);
    }

    @Test
    @DisplayName("materialStatus 为 null → 按 NONE 处理（VERIFIABLE 被中性化）")
    void nullMaterialStatus_treatedAsNone() {
        ComprehensiveEvaluationResult result = result("VERIFIABLE", "8.0", "真实");

        policy.apply(result, null);

        assertNeutralized(result);
    }

    @Test
    @DisplayName("强制中性化：分数精确为 5.0，explanation 整体替换（不保留原文、不追加）")
    void neutralizedScoreAndExplanationReplacedWholly() {
        ComprehensiveEvaluationResult result = result("VERIFIABLE", "9.5", "该项目明显造假，真实性极低");

        policy.apply(result, ProjectMaterialStatus.NONE);

        ComprehensiveEvaluationResult.DimensionItem dimension = result.getDimensionScores().getProjectAuthenticity();
        assertEquals(0, new BigDecimal("5.0").compareTo(dimension.getScore()), "必须精确为 5.0");
        assertEquals(ProjectAuthenticityPolicy.NEUTRAL_EXPLANATION, dimension.getExplanation());
        assertFalse(dimension.getExplanation().contains("造假"),
                "中性化必须整体替换 explanation，不能保留模型原有的错误判断");
        assertFalse(dimension.getExplanation().startsWith("该项目明显造假"),
                "不得采用末尾追加的方式");
    }

    // ==================== 保留路径 ====================

    @Test
    @DisplayName("HAS_MATERIAL + VERIFIABLE + score>=5 → 保留模型判断")
    void hasMaterialVerifiable_aboveNeutral_kept() {
        ComprehensiveEvaluationResult result = result("VERIFIABLE", "8.0", "与简历项目材料一致");

        policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL);

        ComprehensiveEvaluationResult.DimensionItem dimension = result.getDimensionScores().getProjectAuthenticity();
        assertEquals(0, new BigDecimal("8.0").compareTo(dimension.getScore()));
        assertEquals("与简历项目材料一致", dimension.getExplanation());
    }

    @Test
    @DisplayName("HAS_MATERIAL + VERIFIABLE + score=5（边界）→ 保留")
    void hasMaterialVerifiable_exactlyNeutral_kept() {
        ComprehensiveEvaluationResult result = result("VERIFIABLE", "5.0", "中性");

        policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL);

        assertEquals(0, new BigDecimal("5.0")
                .compareTo(result.getDimensionScores().getProjectAuthenticity().getScore()));
        assertEquals("中性", result.getDimensionScores().getProjectAuthenticity().getExplanation());
    }

    @Test
    @DisplayName("NONE + CONTRADICTION + [E2] + score<5 → 保留（同场回答矛盾不依赖简历材料）")
    void noneContradictionWithE2_belowNeutral_kept() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "4.0",
                "[E2] 同一项目的前后回答对是否使用分库分表给出了相反说法");

        policy.apply(result, ProjectMaterialStatus.NONE);

        assertEquals(0, new BigDecimal("4.0")
                .compareTo(result.getDimensionScores().getProjectAuthenticity().getScore()));
    }

    @Test
    @DisplayName("NO_MATERIAL + CONTRADICTION + [E2] + score<5 → 保留")
    void noMaterialContradictionWithE2_belowNeutral_kept() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "3.5",
                "[E2] 前后回答对项目上线时间与负责模块的陈述互相冲突");

        policy.apply(result, ProjectMaterialStatus.NO_MATERIAL);

        assertEquals(0, new BigDecimal("3.5")
                .compareTo(result.getDimensionScores().getProjectAuthenticity().getScore()));
    }

    @Test
    @DisplayName("HAS_MATERIAL + CONTRADICTION + [E1] + score<5 → 保留")
    void hasMaterialContradictionWithE1_belowNeutral_kept() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "3.0",
                "[E1] 回答称自己主导了分库分表，但简历项目职责只写了接口联调");

        policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL);

        assertEquals(0, new BigDecimal("3.0")
                .compareTo(result.getDimensionScores().getProjectAuthenticity().getScore()));
    }

    @Test
    @DisplayName("HAS_MATERIAL + CONTRADICTION + [E2] + score<5 → 保留")
    void hasMaterialContradictionWithE2_belowNeutral_kept() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "4.5",
                "[E2] 同一项目在两道题中的并发量描述相差一个数量级");

        policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL);

        assertEquals(0, new BigDecimal("4.5")
                .compareTo(result.getDimensionScores().getProjectAuthenticity().getScore()));
    }

    // ==================== BUSINESS_VALIDATION 路径 ====================

    @Test
    @DisplayName("HAS_MATERIAL + VERIFIABLE + score<5 → BUSINESS_VALIDATION")
    void hasMaterialVerifiable_belowNeutral_rejected() {
        ComprehensiveEvaluationResult result = result("VERIFIABLE", "4.0", "材料可核验但给低分");

        assertBusinessValidation(() -> policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL));
    }

    @Test
    @DisplayName("NONE + CONTRADICTION 无 [E2] → BUSINESS_VALIDATION")
    void noneContradictionWithoutE2_rejected() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "3.0", "项目看起来不真实");

        assertBusinessValidation(() -> policy.apply(result, ProjectMaterialStatus.NONE));
    }

    @Test
    @DisplayName("NO_MATERIAL + CONTRADICTION 无 [E2] → BUSINESS_VALIDATION")
    void noMaterialContradictionWithoutE2_rejected() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "2.0", "疑似编造项目");

        assertBusinessValidation(() -> policy.apply(result, ProjectMaterialStatus.NO_MATERIAL));
    }

    @Test
    @DisplayName("NONE + CONTRADICTION + score>=5 → BUSINESS_VALIDATION")
    void noneContradictionAboveNeutral_rejected() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "7.0", "[E2] 前后矛盾");

        assertBusinessValidation(() -> policy.apply(result, ProjectMaterialStatus.NONE));
    }

    @Test
    @DisplayName("HAS_MATERIAL + CONTRADICTION 无 E1/E2 标签 → BUSINESS_VALIDATION")
    void hasMaterialContradictionWithoutTags_rejected() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "3.0", "项目描述与回答不太一致");

        assertBusinessValidation(() -> policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL));
    }

    @Test
    @DisplayName("HAS_MATERIAL + CONTRADICTION + score>=5 → BUSINESS_VALIDATION")
    void hasMaterialContradictionAboveNeutral_rejected() {
        ComprehensiveEvaluationResult result = result("CONTRADICTION", "6.0", "[E1] 与简历材料冲突");

        assertBusinessValidation(() -> policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL));
    }

    @Test
    @DisplayName("标签只识别严格字面 [E1] / [E2]：E1、[e1]、(E2) 都不算")
    void tagsRequireStrictLiteral() {
        for (String explanation : new String[]{
                "E1 回答与简历冲突",
                "[e1] 回答与简历冲突",
                "(E2) 前后矛盾",
                "【E2】前后矛盾",
                "[E1-项目] 回答与简历冲突"}) {
            ComprehensiveEvaluationResult result = result("CONTRADICTION", "3.0", explanation);
            assertBusinessValidation(() -> policy.apply(result, ProjectMaterialStatus.HAS_MATERIAL),
                    "非严格标签必须被拒绝：" + explanation);
        }
    }

    // ==================== DTO 校验（非法枚举值） ====================

    @Test
    @DisplayName("非法 projectVerifiability 由 DTO @Pattern 拒绝，缺失/合法值通过")
    void projectVerifiabilityValidatedByDto() {
        assertEquals(0, violationsOfVerifiability(result("VERIFIABLE", "6.0", "x")).size());
        assertEquals(0, violationsOfVerifiability(result("CONTRADICTION", "6.0", "x")).size());
        assertEquals(0, violationsOfVerifiability(result("INSUFFICIENT_MATERIAL", "6.0", "x")).size());
        assertEquals(0, violationsOfVerifiability(result(null, "6.0", "x")).size(),
                "缺失必须放行，由策略按 INSUFFICIENT_MATERIAL 兜底");

        Set<ConstraintViolation<ComprehensiveEvaluationResult>> illegal =
                violationsOfVerifiability(result("TRUSTWORTHY", "6.0", "x"));
        assertFalse(illegal.isEmpty(), "非法枚举值必须被拒绝，不得放宽取值范围");
    }

    // ==================== 夹具与断言 ====================

    /** 只取 projectVerifiability 字段上的约束违规（其余字段在策略测试中不关心） */
    private Set<ConstraintViolation<ComprehensiveEvaluationResult>> violationsOfVerifiability(
            ComprehensiveEvaluationResult result) {
        return validator.validate(result).stream()
                .filter(violation -> "projectVerifiability".equals(violation.getPropertyPath().toString()))
                .collect(java.util.stream.Collectors.toSet());
    }

    private ComprehensiveEvaluationResult result(String verdict, String score, String explanation) {
        ComprehensiveEvaluationResult result = new ComprehensiveEvaluationResult();
        ComprehensiveEvaluationResult.DimensionScores dimensions = new ComprehensiveEvaluationResult.DimensionScores();
        dimensions.setTechnicalDepth(dimension("6.0", "技术"));
        dimensions.setProblemSolving(dimension("6.0", "问题"));
        dimensions.setProjectAuthenticity(dimension(score, explanation));
        dimensions.setCommunication(dimension("6.0", "沟通"));
        dimensions.setJdFit(dimension("6.0", "JD"));
        result.setDimensionScores(dimensions);
        result.setProjectVerifiability(verdict);
        return result;
    }

    private ComprehensiveEvaluationResult.DimensionItem dimension(String score, String explanation) {
        ComprehensiveEvaluationResult.DimensionItem item = new ComprehensiveEvaluationResult.DimensionItem();
        item.setScore(new BigDecimal(score));
        item.setExplanation(explanation);
        return item;
    }

    private void assertNeutralized(ComprehensiveEvaluationResult result) {
        ComprehensiveEvaluationResult.DimensionItem dimension = result.getDimensionScores().getProjectAuthenticity();
        assertEquals(0, new BigDecimal("5.0").compareTo(dimension.getScore()),
                "所有强制中性化路径都必须把 score 设置为 5.0");
        assertEquals(ProjectAuthenticityPolicy.NEUTRAL_EXPLANATION, dimension.getExplanation(),
                "所有强制中性化路径都必须整体替换 explanation");
    }

    private void assertBusinessValidation(Runnable action) {
        assertBusinessValidation(action, "必须抛 BUSINESS_VALIDATION");
    }

    private void assertBusinessValidation(Runnable action, String message) {
        AiServiceException exception = assertThrows(AiServiceException.class, action::run, message);
        assertEquals(AiErrorType.BUSINESS_VALIDATION, exception.getErrorType(), message);
    }

}
