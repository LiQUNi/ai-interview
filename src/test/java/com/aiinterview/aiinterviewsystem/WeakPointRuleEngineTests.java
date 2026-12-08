package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.service.evaluate.WeakPointRuleEngine;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 薄弱点规则引擎单元测试：形成、改善、关闭、连续通过中断、阈值边界。
 */
class WeakPointRuleEngineTests {

    private final WeakPointRuleEngine engine = new WeakPointRuleEngine();

    @Test
    void twoLowScores_formWeakPoint() {
        WeakPointRuleEngine.SkillCounters counters = engine.compute(List.of(score(5), score(5)));
        assertTrue(engine.shouldCreate(counters));
        assertEquals(2, counters.lowCount());
        assertEquals(WeakPoint.STATUS_ACTIVE, engine.decideStatus(counters));
    }

    @Test
    void oneLowScore_noWeakPoint() {
        WeakPointRuleEngine.SkillCounters counters = engine.compute(List.of(score(5), score(7)));
        assertFalse(engine.shouldCreate(counters));
    }

    @Test
    void thresholdBoundary_score6IsNotLow_score7IsNotHigh() {
        // 6 分：不是低分（>=6），也不是通过（<7）→ 中断连续通过
        WeakPointRuleEngine.SkillCounters counters = engine.compute(List.of(score(6), score(7)));
        assertEquals(0, counters.lowCount());
        assertEquals(0, counters.highCount());
        assertEquals(1, counters.consecutivePassCount());
        // 7 分：是低分阈值边界之上的通过分，但不是高分
        WeakPointRuleEngine.SkillCounters passCounters = engine.compute(List.of(score(7), score(7)));
        assertEquals(0, passCounters.lowCount());
        assertEquals(0, passCounters.highCount());
        assertEquals(2, passCounters.consecutivePassCount());
    }

    @Test
    void twoHighScores_improvementTrend() {
        WeakPointRuleEngine.SkillCounters counters = engine.compute(List.of(score(5), score(5), score(8), score(8)));
        assertEquals(2, counters.highCount());
        assertEquals(WeakPoint.STATUS_IMPROVING, engine.decideStatus(counters));
    }

    @Test
    void threeConsecutivePasses_close() {
        WeakPointRuleEngine.SkillCounters counters = engine.compute(List.of(score(5), score(5), score(8), score(8), score(8)));
        assertEquals(3, counters.consecutivePassCount());
        assertEquals(WeakPoint.STATUS_CLOSED, engine.decideStatus(counters));
    }

    @Test
    void lowScore_interruptsPassStreak() {
        // 8,8 连续通过两次后出现 5 分 → 连续通过清零
        WeakPointRuleEngine.SkillCounters counters = engine.compute(List.of(score(8), score(8), score(5), score(8), score(8)));
        assertEquals(2, counters.consecutivePassCount());
        assertEquals(WeakPoint.STATUS_IMPROVING, engine.decideStatus(counters));
    }

    @Test
    void neutralScore_interruptsPassStreak() {
        // score=6（既非低分也非通过）也中断连续通过
        WeakPointRuleEngine.SkillCounters counters = engine.compute(List.of(score(8), score(6), score(8), score(8)));
        assertEquals(2, counters.consecutivePassCount());
        assertFalse(engine.shouldCreate(counters));
    }

    @Test
    void counters_trackLastScore() {
        WeakPointRuleEngine.SkillCounters counters = engine.compute(List.of(score(5), score(9)));
        assertEquals(2L, counters.lastScoreId());
        assertEquals(new BigDecimal("9"), counters.lastScoreValue());
    }

    @Test
    void deriveWeaknessType_byLevel() {
        assertEquals("CONCEPT", engine.deriveWeaknessType(List.of(score(5, "L1"))));
        assertEquals("DEPTH", engine.deriveWeaknessType(List.of(score(5, "L2"))));
        assertEquals("PROJECT_PRACTICE", engine.deriveWeaknessType(List.of(score(5, "L3"))));
        // 混合：有 L1 优先 CONCEPT；L2+L3 → DEPTH
        assertEquals("CONCEPT", engine.deriveWeaknessType(List.of(score(5, "L3"), score(5, "L1"))));
        assertEquals("DEPTH", engine.deriveWeaknessType(List.of(score(5, "L4"), score(5, "L2"))));
    }

    private long nextId = 1;

    private AnswerScore score(int value) {
        return score(value, "L3");
    }

    private AnswerScore score(int value, String level) {
        AnswerScore score = new AnswerScore();
        score.setId(nextId++);
        score.setScore(BigDecimal.valueOf(value));
        score.setCapabilityLevel(level);
        return score;
    }

}
