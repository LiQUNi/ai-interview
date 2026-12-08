package com.aiinterview.aiinterviewsystem.service.interview.consistency;

/**
 * 题目正文与目标技能一致性判定的三态结果（决策 D-05）。
 *
 * 三态而非二态的原因：规则无法判断时必须显式区分"不知道"，
 * 否则只能二选一——要么放行未验证题目（伪造一致），要么误杀合法题目。
 */
public enum QuestionConsistency {

    /** 规则或 AI 能确定题目正文确实考察目标技能 */
    CONSISTENT,

    /** 规则或 AI 能确定题目正文考察的是别的技能（或与目标技能无关） */
    INCONSISTENT,

    /** 规则与 AI 都无法确定（例如正文为纯场景描述、未出现任何技能名） */
    UNDETERMINED

}
