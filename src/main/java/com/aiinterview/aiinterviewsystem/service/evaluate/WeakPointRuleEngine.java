package com.aiinterview.aiinterviewsystem.service.evaluate;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * 薄弱点规则引擎（纯计算，可单元测试）：
 *
 * - 低分：score < 6，累计 2 次形成薄弱点；
 * - 改善：score > 7，累计 2 次标记改善趋势（IMPROVING）；
 * - 通过：score >= 7；连续 3 次通过允许关闭薄弱点（CLOSED）；
 * - 未通过（score < 7）会中断连续通过计数。
 *
 * 计数基于"用户 × 技能"的评分历史（按时间顺序）整体重算，
 * 同一评分记录在一次重算中只参与一次，天然防止重复计数。
 */
@Component
public class WeakPointRuleEngine {

    public static final BigDecimal LOW_THRESHOLD = new BigDecimal("6");
    public static final BigDecimal HIGH_THRESHOLD = new BigDecimal("7");
    public static final BigDecimal PASS_THRESHOLD = new BigDecimal("7");

    public static final int FORM_LOW_COUNT = 2;
    public static final int IMPROVE_HIGH_COUNT = 2;
    public static final int CLOSE_PASS_COUNT = 3;

    /**
     * 某技能的评分历史统计（按时间升序传入）。
     */
    public record SkillCounters(int lowCount, int highCount, int consecutivePassCount,
                                Long lastScoreId, BigDecimal lastScoreValue) {
    }

    public SkillCounters compute(List<AnswerScore> chronologicalScores) {
        int low = 0;
        int high = 0;
        int consecutivePass = 0;
        Long lastScoreId = null;
        BigDecimal lastScoreValue = null;
        for (AnswerScore score : chronologicalScores) {
            if (score.getScore().compareTo(LOW_THRESHOLD) < 0) {
                low++;
            }
            if (score.getScore().compareTo(HIGH_THRESHOLD) > 0) {
                high++;
            }
            if (score.getScore().compareTo(PASS_THRESHOLD) >= 0) {
                consecutivePass++;
            } else {
                consecutivePass = 0;
            }
            lastScoreId = score.getId();
            lastScoreValue = score.getScore();
        }
        return new SkillCounters(low, high, consecutivePass, lastScoreId, lastScoreValue);
    }

    /**
     * 是否满足形成薄弱点条件（累计低分次数达标）。
     */
    public boolean shouldCreate(SkillCounters counters) {
        return counters.lowCount() >= FORM_LOW_COUNT;
    }

    /**
     * 根据计数决定状态：连续通过达标 → CLOSED；改善次数达标 → IMPROVING；否则 ACTIVE。
     */
    public String decideStatus(SkillCounters counters) {
        if (counters.consecutivePassCount() >= CLOSE_PASS_COUNT) {
            return WeakPoint.STATUS_CLOSED;
        }
        if (counters.highCount() >= IMPROVE_HIGH_COUNT) {
            return WeakPoint.STATUS_IMPROVING;
        }
        return WeakPoint.STATUS_ACTIVE;
    }

    /**
     * 由低分记录推导薄弱点类型（最近的低分优先）：
     * L1 → CONCEPT；L2 → DEPTH；L3 及以上 → PROJECT_PRACTICE。
     * COMMUNICATION 类型保留给后续有结构化表达证据时使用。
     */
    public String deriveWeaknessType(List<AnswerScore> lowScoresMostRecentFirst) {
        boolean anyL2 = false;
        for (AnswerScore score : lowScoresMostRecentFirst) {
            if ("L1".equals(score.getCapabilityLevel())) {
                return "CONCEPT";
            }
            if ("L2".equals(score.getCapabilityLevel())) {
                anyL2 = true;
            }
        }
        if (anyL2) {
            return "DEPTH";
        }
        return "PROJECT_PRACTICE";
    }

}
