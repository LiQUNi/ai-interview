package com.aiinterview.aiinterviewsystem.service.evaluate.project;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 项目真实性评分的确定性策略（审计 F-05）。
 *
 * <p>目标：把 {@code projectAuthenticity} 的评价范围收敛为"项目真实性"，
 * 把技术深度、实践深度、回答长短、evidence 是否充分等一律交还给
 * {@code technicalDepth} / {@code confidence} / {@code evidenceSufficiency}。
 *
 * <p>策略只消费四样东西：{@link ProjectMaterialStatus}、{@link ProjectVerifiability}、
 * {@code projectAuthenticity.score}、{@code projectAuthenticity.explanation}。
 * 不得散落到 Controller / Assembler / Prompt 或多处 Service。
 *
 * <p><b>决策表</b>（score 阈值 5 分为中性线）：
 * <pre>
 * materialStatus  verdict                 原始 score   后端处理
 * NONE           任意非 CONTRADICTION      任意        强制中性 5.0
 * NONE           CONTRADICTION             &lt; 5        仅当存在 [E2] 才保留
 * NONE           CONTRADICTION             &gt;= 5       BUSINESS_VALIDATION
 * NO_MATERIAL    任意非 CONTRADICTION      任意        强制中性 5.0
 * NO_MATERIAL    CONTRADICTION             &lt; 5        仅当存在 [E2] 才保留
 * NO_MATERIAL    CONTRADICTION             &gt;= 5       BUSINESS_VALIDATION
 * HAS_MATERIAL   VERIFIABLE                &gt;= 5       保留
 * HAS_MATERIAL   VERIFIABLE                &lt; 5        BUSINESS_VALIDATION
 * HAS_MATERIAL   CONTRADICTION             &lt; 5        必须存在 [E1] 或 [E2]
 * HAS_MATERIAL   CONTRADICTION             &gt;= 5       BUSINESS_VALIDATION
 * 任意           INSUFFICIENT_MATERIAL     任意        强制中性 5.0
 * 任意           null / 缺失               任意        按 INSUFFICIENT_MATERIAL 处理
 * </pre>
 *
 * <p>所有强制中性化路径都把 score 置为 {@code 5.0} 并<b>整体替换</b> explanation，
 * 不在模型原文末尾追加说明——否则模型可能已经把"材料不足"写成了"项目造假"，追加式文案无法消除该判断。
 *
 * <p>后端只检查 {@code [E1]} / {@code [E2]} 标签是否出现，
 * <b>不</b>声称能够确定性验证 explanation 中的事实是否真实。
 */
@Component
public class ProjectAuthenticityPolicy {

    /** 中性占位分 */
    public static final BigDecimal NEUTRAL_SCORE = new BigDecimal("5.0");

    /** 真实性中性化的统一文案（整体替换，不追加） */
    public static final String NEUTRAL_EXPLANATION =
            "现有简历材料不足以核验项目真实性，本维度按中性 5 分占位；"
                    + "该分数不代表项目真实性已得到证实，也不代表存在真实性问题。";

    /** 中性线：score 小于该值视为"低于中性" */
    private static final BigDecimal NEUTRAL_THRESHOLD = new BigDecimal("5");

    private static final String TAG_E1 = "[E1]";

    private static final String TAG_E2 = "[E2]";

    /**
     * 执行确定性策略，必要时就地改写 {@code dimensionScores.projectAuthenticity}。
     *
     * @param result         AI 综合评分结果（已通过 jakarta 校验与 EvaluationValidator 业务校验）
     * @param materialStatus 同一次组装产出的项目材料状态（null 按 NONE 处理）
     * @throws AiServiceException {@link AiErrorType#BUSINESS_VALIDATION}：模型给出的
     *                            verdict 与分数/标签自相矛盾，进入现有报告失败与重试链路
     */
    public void apply(ComprehensiveEvaluationResult result, ProjectMaterialStatus materialStatus) {
        if (result == null) {
            throw businessValidation("AI评分结果为空，无法执行项目真实性策略");
        }
        ProjectMaterialStatus status = materialStatus == null ? ProjectMaterialStatus.NONE : materialStatus;
        ProjectVerifiability verdict = resolveVerdict(result.getProjectVerifiability());
        ComprehensiveEvaluationResult.DimensionItem dimension = projectAuthenticity(result);
        BigDecimal score = dimension.getScore();
        if (score == null) {
            throw businessValidation("AI评分结果缺少projectAuthenticity.score");
        }
        String explanation = dimension.getExplanation() == null ? "" : dimension.getExplanation();

        switch (verdict) {
            case INSUFFICIENT_MATERIAL -> neutralize(dimension);
            case VERIFIABLE -> applyVerifiable(dimension, status, score);
            case CONTRADICTION -> applyContradiction(dimension, status, score, explanation);
        }
    }

    /**
     * 缺失 / 空白按 INSUFFICIENT_MATERIAL 处理；非法枚举值在 DTO 的 {@code @Pattern} 阶段已被拒绝，
     * 这里只做防御性拒绝，不放宽取值范围。
     */
    private ProjectVerifiability resolveVerdict(String raw) {
        if (raw == null || raw.isBlank()) {
            return ProjectVerifiability.INSUFFICIENT_MATERIAL;
        }
        for (ProjectVerifiability value : ProjectVerifiability.values()) {
            if (value.name().equals(raw)) {
                return value;
            }
        }
        throw businessValidation("AI评分结果projectVerifiability不合法：" + raw);
    }

    private void applyVerifiable(ComprehensiveEvaluationResult.DimensionItem dimension,
                                 ProjectMaterialStatus status,
                                 BigDecimal score) {
        if (status != ProjectMaterialStatus.HAS_MATERIAL) {
            // 没有材料却声称可核验：不可信，按中性占位
            neutralize(dimension);
            return;
        }
        if (score.compareTo(NEUTRAL_THRESHOLD) < 0) {
            throw businessValidation(
                    "AI评分结果自相矛盾：projectVerifiability=VERIFIABLE 但projectAuthenticity低于中性线");
        }
        // 有材料 + 可核验 + 不低于中性线：保留模型判断
    }

    private void applyContradiction(ComprehensiveEvaluationResult.DimensionItem dimension,
                                    ProjectMaterialStatus status,
                                    BigDecimal score,
                                    String explanation) {
        boolean belowNeutral = score.compareTo(NEUTRAL_THRESHOLD) < 0;
        if (status == ProjectMaterialStatus.HAS_MATERIAL) {
            if (belowNeutral && (explanation.contains(TAG_E1) || explanation.contains(TAG_E2))) {
                return;
            }
            throw businessValidation(
                    "AI评分结果自相矛盾：projectVerifiability=CONTRADICTION 缺少[E1]/[E2]依据或分数不低于中性线");
        }
        // NONE / NO_MATERIAL：没有可用的简历项目材料，E1 不可用，只接受同场回答之间的 E2
        if (belowNeutral && explanation.contains(TAG_E2)) {
            return;
        }
        throw businessValidation(
                "AI评分结果自相矛盾：无简历项目材料时projectVerifiability=CONTRADICTION 必须提供[E2]依据且低于中性线");
    }

    private void neutralize(ComprehensiveEvaluationResult.DimensionItem dimension) {
        dimension.setScore(NEUTRAL_SCORE);
        dimension.setExplanation(NEUTRAL_EXPLANATION);
    }

    private ComprehensiveEvaluationResult.DimensionItem projectAuthenticity(
            ComprehensiveEvaluationResult result) {
        ComprehensiveEvaluationResult.DimensionScores dimensions = result.getDimensionScores();
        if (dimensions == null || dimensions.getProjectAuthenticity() == null) {
            throw businessValidation("AI评分结果缺少projectAuthenticity维度");
        }
        return dimensions.getProjectAuthenticity();
    }

    private AiServiceException businessValidation(String message) {
        return new AiServiceException(AiErrorType.BUSINESS_VALIDATION, message);
    }

}
