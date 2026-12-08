package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.service.evaluate.ScoreCalculator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 评分计算器单元测试：舍入规则、五维度加权、技能聚合。
 */
class ScoreCalculatorTests {

    private final ScoreCalculator calculator = new ScoreCalculator();

    @Test
    void roundScore_halvesUp() {
        assertEquals(new BigDecimal("7.6"), calculator.roundScore(new BigDecimal("7.55")));
        assertEquals(new BigDecimal("7.5"), calculator.roundScore(new BigDecimal("7.54")));
        assertEquals(new BigDecimal("7.5"), calculator.roundScore(new BigDecimal("7.5")));
        assertEquals(new BigDecimal("10.0"), calculator.roundScore(new BigDecimal("10.0")));
    }

    @Test
    void totalScore_weightedSum() {
        // 8*0.30 + 7*0.25 + 6*0.20 + 5*0.10 + 4*0.15 = 6.45
        ComprehensiveEvaluationResult.DimensionScores dims = dims("8.0", "7.0", "6.0", "5.0", "4.0");
        assertEquals(new BigDecimal("6.45"), calculator.totalScore(dims));
    }

    @Test
    void totalScore_notSimpleAverage() {
        // 全部 8 分时总分 8.00；说明公式是加权而非平均（平均也是8，用混合分验证区别）
        assertEquals(new BigDecimal("8.00"), calculator.totalScore(dims("8.0", "8.0", "8.0", "8.0", "8.0")));
        // 10,10,10,1,1 => 3+2.5+2+0.1+0.15=7.75（平均为6.4，差异明显）
        assertEquals(new BigDecimal("7.75"), calculator.totalScore(dims("10.0", "10.0", "10.0", "1.0", "1.0")));
    }

    @Test
    void totalScore_roundsToTwoDecimals_halfUp() {
        // 8.1*0.30+7.1*0.25+6.1*0.20+5.1*0.10+4.1*0.15 = 2.43+1.775+1.22+0.51+0.615=6.55
        assertEquals(new BigDecimal("6.55"), calculator.totalScore(dims("8.1", "7.1", "6.1", "5.1", "4.1")));
        // 7.3*0.30+6.4*0.25+5.5*0.20+8.2*0.10+9.9*0.15 = 2.19+1.6+1.1+0.82+1.485=7.195 -> 7.20
        assertEquals(new BigDecimal("7.20"), calculator.totalScore(dims("7.3", "6.4", "5.5", "8.2", "9.9")));
    }

    @Test
    void skillScore_averageOfAnswerScores() {
        assertEquals(new BigDecimal("7.0"), calculator.skillScore(List.of(new BigDecimal("6.0"), new BigDecimal("8.0"))));
        // (5.5+6.0+7.0)/3 = 6.1666 -> 6.17 -> 6.2
        assertEquals(new BigDecimal("6.2"), calculator.skillScore(
                List.of(new BigDecimal("5.5"), new BigDecimal("6.0"), new BigDecimal("7.0"))));
        assertEquals(new BigDecimal("8.0"), calculator.skillScore(List.of(new BigDecimal("8.0"))));
    }

    @Test
    void skillScore_emptyThrows() {
        assertThrows(IllegalArgumentException.class, () -> calculator.skillScore(List.of()));
    }

    private ComprehensiveEvaluationResult.DimensionScores dims(String tech, String ps, String pa, String comm, String jd) {
        ComprehensiveEvaluationResult.DimensionScores result = new ComprehensiveEvaluationResult.DimensionScores();
        result.setTechnicalDepth(dim(tech));
        result.setProblemSolving(dim(ps));
        result.setProjectAuthenticity(dim(pa));
        result.setCommunication(dim(comm));
        result.setJdFit(dim(jd));
        return result;
    }

    private ComprehensiveEvaluationResult.DimensionItem dim(String score) {
        ComprehensiveEvaluationResult.DimensionItem item = new ComprehensiveEvaluationResult.DimensionItem();
        item.setScore(new BigDecimal(score));
        item.setExplanation("依据");
        return item;
    }

}
