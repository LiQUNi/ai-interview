package com.aiinterview.aiinterviewsystem.service.interview.followup;

/**
 * 追问治理裁决结果：决定"能否继续追问当前技能"，以及在不能追问时后端应切换到哪个技能。
 *
 * <p>由 {@link FollowUpGovernor} 产生，是后端治理规则的唯一输出形态。
 * 注意：本裁决<b>不包含结束语义</b>——追问额度耗尽不能成为结束面试的理由（业务规则 R8），
 * 结束只能由第一组的固定优先级条件触发。
 *
 * @param followUpAllowed 是否允许继续追问当前技能
 * @param nextSkill       不允许追问时应切换到的技能（JD 原始展示名）；无可用技能时为 null
 * @param reason          裁决原因（用于日志与失败信息，不参与业务判断）
 */
public record FollowUpAssessment(boolean followUpAllowed, String nextSkill, String reason) {

    public static FollowUpAssessment allow() {
        return new FollowUpAssessment(true, null, "追问额度可用");
    }

    public static FollowUpAssessment switchTo(String nextSkill, String reason) {
        return new FollowUpAssessment(false, nextSkill, reason);
    }

    public static FollowUpAssessment noViableOption(String reason) {
        return new FollowUpAssessment(false, null, reason);
    }

}
