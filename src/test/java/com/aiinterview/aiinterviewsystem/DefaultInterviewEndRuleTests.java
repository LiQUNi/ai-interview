package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.service.interview.DefaultInterviewEndRule;
import com.aiinterview.aiinterviewsystem.service.interview.EndRuleContext;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DefaultInterviewEndRule 结束规则单元测试（U 层，不启动 Spring、不连数据库）。
 *
 * 新规则（第一组 F-03 修复）：<b>有效回答 ≥ 3 且 JD 中 high 技能全部覆盖</b>才允许按正常条件结束。
 * 旧规则"已考察技能非空 + 回答 ≥ 2 轮"已废弃，本文件按新规则重写断言。
 */
class DefaultInterviewEndRuleTests {

    private final DefaultInterviewEndRule endRule = new DefaultInterviewEndRule();

    private EndRuleContext context(int validAnswers, List<String> coveredHigh, List<String> uncoveredHigh) {
        return new EndRuleContext(
                InterviewStatus.WAIT_ANSWER,
                validAnswers,
                validAnswers,
                Stream.concat(coveredHigh.stream(), uncoveredHigh.stream()).toList(),
                coveredHigh,
                uncoveredHigh,
                "Java",
                "FOLLOW_UP");
    }

    @Test
    void oneValidAnswer_neverEnds() {
        // T-16：n=1，即使 high 已覆盖也不允许结束
        assertFalse(endRule.shouldEnd(context(1, List.of("Java"), List.of())));
    }

    @Test
    void twoValidAnswersWithFullCoverage_stillDoesNotEnd() {
        // T-17 / T-22：最少 3 次有效回答是硬门槛
        assertFalse(endRule.shouldEnd(context(2, List.of("Java"), List.of())));
    }

    @Test
    void threeValidAnswersWithFullCoverage_ends() {
        // T-18：n=3 且 high 全部覆盖 → 满足正常结束条件
        assertTrue(endRule.shouldEnd(context(3, List.of("Java"), List.of())));
    }

    @Test
    void threeValidAnswersWithUncoveredHigh_doesNotEnd() {
        // T-19：覆盖不完整时不得结束（即使轮数足够）
        assertFalse(endRule.shouldEnd(context(3, List.of("Java"), List.of("Spring Boot"))));
    }

    @Test
    void emptyHighSkillSet_threeValidAnswersEnds() {
        // T-21：high 集合为空时，达到 3 次有效回答即可结束
        assertTrue(endRule.shouldEnd(context(3, List.of(), List.of())));
    }

    @Test
    void manyAnswersButUncoveredHigh_neverEnds() {
        // 覆盖优先于轮数：只要还有 high 未覆盖，轮数再多也不能按正常条件结束
        assertFalse(endRule.shouldEnd(context(19, List.of("Java"), List.of("Spring Boot"))));
    }

    @Test
    void minimumValidAnswersConstantIsThree() {
        assertTrue(DefaultInterviewEndRule.MIN_VALID_ANSWERS == 3);
    }

}
