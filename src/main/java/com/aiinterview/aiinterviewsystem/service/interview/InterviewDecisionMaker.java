package com.aiinterview.aiinterviewsystem.service.interview;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnswerAnalysisResult;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpAssessment;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillViews;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 面试决策器：AI 只给建议（suggestedNextAction / nextSkill），
 * 最终下一步动作由本组件按<b>固定优先级</b>裁决（已确认的业务规则）：
 *
 * <ol>
 *   <li>有效回答达到 20 次上限 → 强制 END（无论 AI 建议什么，也不看覆盖是否完整）；</li>
 *   <li>有效回答 ≥ 3 且 high 技能全部覆盖 → 强制 END（AI 的 SWITCH / FOLLOW_UP 都不能绕过）；</li>
 *   <li>以上都不满足时参考 AI 建议：
 *     <ul>
 *       <li>SWITCH：nextSkill 必须是 JD 合法技能、未被覆盖、且不是当前技能；
 *           非法或已覆盖时按重要程度顺序选择下一个未覆盖技能；没有可用技能则交给追问治理；</li>
 *       <li>END / FOLLOW_UP / 非法值 / 缺失值：一律交给追问治理裁决。</li>
 *     </ul>
 *   </li>
 *   <li><b>追问治理</b>（审计 F-01）：连续追问、累计追问、追问方向重复任一触发时不允许继续追问，
 *       改为切换到治理器选定的技能；连可用技能都没有时按受控失败处理。</li>
 * </ol>
 *
 * <p>关键约束：追问治理<b>不产生 END</b>。追问额度耗尽不是结束面试的理由，
 * 结束只能由上面的第 1、2 条或用户手动结束触发（否则会与第一组 F-03 的"不得过早结束"冲突）。
 *
 * <p>用户手动结束不经过本组件（由编排服务直接结束，且不受最少回答次数限制）。
 */
@Component
public class InterviewDecisionMaker {

    /** 有效回答次数硬上限：第 20 个回答可以正常保存，之后必须结束面试 */
    public static final int MAX_ANSWERED_ROUNDS = 20;

    private final InterviewEndRule endRule;

    private final SkillNameNormalizer skillNameNormalizer;

    public InterviewDecisionMaker(InterviewEndRule endRule, SkillNameNormalizer skillNameNormalizer) {
        this.endRule = endRule;
        this.skillNameNormalizer = skillNameNormalizer;
    }

    /**
     * 裁决下一步动作。
     *
     * <p>优先级固定（业务规则 R8）：硬上限 → 结束规则 → AI 的 SWITCH 建议 → 追问治理 → AI 的其它建议。
     * 追问治理只影响"继续追问还是切换技能"，<b>不参与结束判定</b>。
     *
     * @param analysis   AI 的回答分析（含建议动作）
     * @param jdSkills   JD 技能视图（按重要程度排序的候选来源）
     * @param context    本轮回答之后的业务状态（计数与覆盖集合均已包含当前回答）
     * @param assessment 追问治理裁决（由 {@link com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpGovernor} 产生）
     */
    public InterviewDecision decide(AnswerAnalysisResult analysis,
                                    List<JdSkillView> jdSkills,
                                    EndRuleContext context,
                                    FollowUpAssessment assessment) {
        // 1. 硬上限：达到 20 次有效回答强制结束，覆盖不完整也必须结束（由报告标记不完整）
        if (context.persistedAnswerCount() >= MAX_ANSWERED_ROUNDS) {
            return InterviewDecision.end();
        }
        // 2. 覆盖完成 + 最少回答次数：强制结束，AI 无法通过 SWITCH / FOLLOW_UP 绕过
        if (endRule.shouldEnd(context)) {
            return InterviewDecision.end();
        }

        String action = analysis.getSuggestedNextAction();
        if ("SWITCH".equals(action)) {
            String candidate = resolveSwitchTarget(
                    analysis.getNextSkill(), jdSkills, context.coveredSkills(), context.currentSkill());
            if (candidate != null) {
                return InterviewDecision.switchTo(candidate, analysis.getNextLevel());
            }
            // AI 建议切换但没有合法目标（全部已覆盖）：交给追问治理裁决
            return governed(analysis, assessment);
        }
        if ("END".equals(action)) {
            // 未满足强制结束条件时忽略 AI 的结束建议，交给追问治理裁决（不得过早结束）
            return governed(analysis, assessment);
        }
        // FOLLOW_UP / 非法值 / 缺失值：一律交给追问治理裁决，不再默认无条件追问
        return governed(analysis, assessment);
    }

    /**
     * 追问治理裁决：允许追问则追问；不允许则切换到治理器选定的技能；
     * 连可用技能都没有时按受控失败处理（不得伪造结束，也不得无限追问）。
     */
    private InterviewDecision governed(AnswerAnalysisResult analysis, FollowUpAssessment assessment) {
        if (assessment.followUpAllowed()) {
            return followUp(analysis);
        }
        if (assessment.nextSkill() != null) {
            return InterviewDecision.switchTo(assessment.nextSkill(), analysis.getNextLevel());
        }
        throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                "当前技能追问额度已用尽，且没有可切换的合法技能（" + assessment.reason()
                        + "），本场面试无法继续生成有效问题");
    }

    private InterviewDecision followUp(AnswerAnalysisResult analysis) {
        return InterviewDecision.followUp(analysis.getFollowUpDirection(), analysis.getCapabilityLevel());
    }

    /**
     * 解析切换目标技能：
     * AI 建议合法（属于 JD、未被覆盖、且不是当前技能）则采用；
     * 否则按重要程度顺序选择第一个未覆盖且非当前的技能；没有可用技能返回 null。
     *
     * 技能比较一律按统一身份（归一化 + 显式别名），输出使用 JD 原始展示名。
     */
    private String resolveSwitchTarget(String aiNextSkill,
                                       List<JdSkillView> jdSkills,
                                       List<String> coveredSkills,
                                       String currentSkill) {
        List<String> coveredIdentities = JdSkillViews.identitiesOf(coveredSkills, skillNameNormalizer);
        String currentIdentity = skillNameNormalizer.identityOf(currentSkill);

        String aiIdentity = skillNameNormalizer.identityOf(aiNextSkill);
        if (aiIdentity != null
                && JdSkillViews.findByIdentity(jdSkills, aiIdentity) != null
                && !coveredIdentities.contains(aiIdentity)
                && !aiIdentity.equals(currentIdentity)) {
            return JdSkillViews.findByIdentity(jdSkills, aiIdentity).originalName();
        }

        return JdSkillViews.orderedNamesByImportance(jdSkills).stream()
                .filter(name -> {
                    String identity = skillNameNormalizer.identityOf(name);
                    return identity != null
                            && !coveredIdentities.contains(identity)
                            && !identity.equals(currentIdentity);
                })
                .findFirst()
                .orElse(null);
    }

}
