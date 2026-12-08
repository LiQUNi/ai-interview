package com.aiinterview.aiinterviewsystem.service.interview;

import com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageResult;

import java.util.List;

/**
 * 结束判断的输入上下文：把"这一轮回答之后"的真实业务状态一次性交给结束规则与决策器。
 *
 * 关键点（审计 F-03 的根因）：所有计数与集合<b>必须包含当前正在提交的回答</b>，
 * 且覆盖集合来自 {@link com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageAnalyzer}
 * 的有效三元组统计，不能用"消息里出现过的技能"或 answer_score 代替。
 *
 * @param status              会话当前落库状态（判断前的状态）
 * @param validAnswerCount    有效回答次数（含当前回答）
 * @param persistedAnswerCount 已持久化回答条数（含当前回答）
 * @param requiredHighSkills  本场要求覆盖的 high 技能
 * @param coveredSkills       已覆盖技能（含非 high，用于避免重复切换）
 * @param uncoveredHighSkills 未覆盖的 high 技能
 * @param currentSkill        当前考察技能
 * @param aiSuggestedAction   AI 建议的下一步动作（仅作参考，最终由后端裁决）
 */
public record EndRuleContext(
        InterviewStatus status,
        int validAnswerCount,
        int persistedAnswerCount,
        List<String> requiredHighSkills,
        List<String> coveredSkills,
        List<String> uncoveredHighSkills,
        String currentSkill,
        String aiSuggestedAction) {

    public EndRuleContext {
        requiredHighSkills = requiredHighSkills == null ? List.of() : List.copyOf(requiredHighSkills);
        coveredSkills = coveredSkills == null ? List.of() : List.copyOf(coveredSkills);
        uncoveredHighSkills = uncoveredHighSkills == null ? List.of() : List.copyOf(uncoveredHighSkills);
    }

    /**
     * 由覆盖分析结果构建上下文。
     */
    public static EndRuleContext from(CoverageResult coverage, InterviewStatus status,
                                      String currentSkill, String aiSuggestedAction) {
        return new EndRuleContext(
                status,
                coverage.validAnswerCount(),
                coverage.persistedAnswerCount(),
                coverage.requiredHighSkills(),
                coverage.coveredSkills(),
                coverage.uncoveredHighSkills(),
                currentSkill,
                aiSuggestedAction);
    }

    /**
     * high 技能是否已全部覆盖。
     */
    public boolean coverageComplete() {
        return uncoveredHighSkills.isEmpty();
    }

}
