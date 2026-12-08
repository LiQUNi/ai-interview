package com.aiinterview.aiinterviewsystem.service.interview;

import org.springframework.stereotype.Component;

/**
 * 默认结束规则（可解释、可替换）：<b>最少 3 次有效回答 + JD 中 high 技能全部覆盖</b>。
 *
 * 与旧实现的差别（审计 F-03 的修复点）：
 * - 旧规则只看"已考察技能非空 + 回答 ≥ 2 轮"，与 JD 要求无关，导致同一技能答两轮就能结束；
 * - 新规则要求 high 技能集合被有效三元组全部覆盖，high 集合为空时 3 次有效回答即可结束；
 * - 计数与覆盖集合由 {@link com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageAnalyzer}
 *   统一计算，且已包含当前正在提交的回答，不存在 off-by-one。
 *
 * 20 次有效回答的硬上限在 {@link InterviewDecisionMaker} 中优先处理，不属于本规则。
 */
@Component
public class DefaultInterviewEndRule implements InterviewEndRule {

    /** 允许按正常条件自动结束所需的最少有效回答次数 */
    public static final int MIN_VALID_ANSWERS = 3;

    @Override
    public boolean shouldEnd(EndRuleContext context) {
        return context.validAnswerCount() >= MIN_VALID_ANSWERS && context.coverageComplete();
    }

}
