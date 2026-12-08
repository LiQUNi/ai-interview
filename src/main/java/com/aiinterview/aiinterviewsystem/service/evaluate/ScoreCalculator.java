package com.aiinterview.aiinterviewsystem.service.evaluate;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 评分计算器：所有分数舍入与总分公式的唯一权威实现。
 *
 * 规则（报告、session_summary、interview_session.score 必须完全一致）：
 * - 单题分与五维度分：保留 1 位小数（HALF_UP）；
 * - 技能分 = 该技能全部单题分（已舍入）的算术平均，保留 1 位小数（HALF_UP），可复算；
 * - 总分 = Σ(维度分 × 权重)，维度分取已舍入后的值，结果保留 2 位小数（HALF_UP）。
 *
 * 五维度权重：技术深度 30%、问题解决 25%、项目真实性 20%、沟通表达 10%、JD匹配 15%。
 */
@Component
public class ScoreCalculator {

    public static final BigDecimal WEIGHT_TECHNICAL_DEPTH = new BigDecimal("0.30");
    public static final BigDecimal WEIGHT_PROBLEM_SOLVING = new BigDecimal("0.25");
    public static final BigDecimal WEIGHT_PROJECT_AUTHENTICITY = new BigDecimal("0.20");
    public static final BigDecimal WEIGHT_COMMUNICATION = new BigDecimal("0.10");
    public static final BigDecimal WEIGHT_JD_FIT = new BigDecimal("0.15");

    /**
     * 单题分 / 维度分：保留 1 位小数。
     */
    public BigDecimal roundScore(BigDecimal score) {
        return score.setScale(1, RoundingMode.HALF_UP);
    }

    /**
     * 技能分：该技能全部单题分的算术平均，保留 1 位小数。
     * 明确不使用整场总分代替技能分。
     */
    public BigDecimal skillScore(List<BigDecimal> answerScores) {
        if (answerScores == null || answerScores.isEmpty()) {
            throw new IllegalArgumentException("技能分计算失败：没有可聚合的单题分");
        }
        BigDecimal sum = answerScores.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(answerScores.size()), 2, RoundingMode.HALF_UP)
                .setScale(1, RoundingMode.HALF_UP);
    }

    /**
     * 总分：Σ(维度分 × 权重)，保留 2 位小数。
     * 入参为已舍入到 1 位小数的五维度分。
     */
    public BigDecimal totalScore(ComprehensiveEvaluationResult.DimensionScores dimensions) {
        BigDecimal total = dimensions.getTechnicalDepth().getScore().multiply(WEIGHT_TECHNICAL_DEPTH)
                .add(dimensions.getProblemSolving().getScore().multiply(WEIGHT_PROBLEM_SOLVING))
                .add(dimensions.getProjectAuthenticity().getScore().multiply(WEIGHT_PROJECT_AUTHENTICITY))
                .add(dimensions.getCommunication().getScore().multiply(WEIGHT_COMMUNICATION))
                .add(dimensions.getJdFit().getScore().multiply(WEIGHT_JD_FIT));
        return total.setScale(2, RoundingMode.HALF_UP);
    }

}
