package com.aiinterview.aiinterviewsystem.service.interview;

/**
 * 后端裁决的面试下一步决策。
 * 由 {@link InterviewDecisionMaker} 根据 AI 分析建议 + 业务规则产生，
 * 是状态迁移的唯一依据。
 */
public record InterviewDecision(
        InterviewStatus nextStatus,
        String nextSkill,
        String nextLevel,
        String followUpDirection) {

    public static InterviewDecision followUp(String followUpDirection, String currentLevel) {
        return new InterviewDecision(InterviewStatus.FOLLOW_UP, null, currentLevel, followUpDirection);
    }

    public static InterviewDecision switchTo(String skill, String level) {
        return new InterviewDecision(InterviewStatus.SWITCH, skill, level, null);
    }

    public static InterviewDecision end() {
        return new InterviewDecision(InterviewStatus.END, null, null, null);
    }

}
