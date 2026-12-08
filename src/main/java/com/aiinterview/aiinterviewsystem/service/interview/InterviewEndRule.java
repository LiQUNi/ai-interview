package com.aiinterview.aiinterviewsystem.service.interview;

/**
 * 面试结束规则策略（可替换）。
 *
 * 职责：回答"现在是否已经满足<b>正常结束</b>条件"。
 * 强制结束的完整优先级由 {@link InterviewDecisionMaker} 统一编排：
 * <ol>
 *   <li>用户手动结束 → 立即结束（不经过本规则）；</li>
 *   <li>有效回答达到 20 次上限 → 强制结束（不经过本规则）；</li>
 *   <li>有效回答 ≥ 3 且 high 技能全部覆盖 → 本规则返回 true，强制结束；</li>
 *   <li>以上都不满足 → 才参考 AI 的 END / SWITCH / FOLLOW_UP 建议。</li>
 * </ol>
 *
 * 实现必须只依据 {@link EndRuleContext} 中的业务事实，不得读取消息文本或调用 AI。
 */
public interface InterviewEndRule {

    /**
     * @param context 本轮回答之后的完整业务状态（计数与覆盖集合均已包含当前回答）
     * @return true 表示满足正常结束条件
     */
    boolean shouldEnd(EndRuleContext context);

}
