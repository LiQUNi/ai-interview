package com.aiinterview.aiinterviewsystem.service.interview.coverage;

import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillViews;

import java.util.List;

/**
 * 技能覆盖分析结果（面试结束判断与报告生成的唯一口径）。
 *
 * @param requiredHighSkills  本场要求覆盖的 high 技能（JD 原始名，JD 顺序）
 * @param coveredHighSkills   已覆盖的 high 技能（JD 原始名，JD 顺序）
 * @param uncoveredHighSkills 未覆盖的 high 技能（JD 原始名，JD 顺序）
 * @param coveredSkills       所有已形成有效三元组的技能（含非 high，JD 顺序）
 * @param validAnswerCount    有效回答次数（通过全部三元组校验的回答数）
 * @param persistedAnswerCount 已持久化的回答条数（ANSWER 消息数，用于 20 次硬上限）
 * @param complete            是否已覆盖全部 high 技能
 */
public record CoverageResult(
        List<String> requiredHighSkills,
        List<String> coveredHighSkills,
        List<String> uncoveredHighSkills,
        List<String> coveredSkills,
        int validAnswerCount,
        int persistedAnswerCount,
        boolean complete) {

    /**
     * 空覆盖结果（无 JD 技能或会话尚无消息时使用）。
     */
    public static CoverageResult empty(List<JdSkillView> jdSkills) {
        List<String> requiredHigh = JdSkillViews.highSkillNames(jdSkills == null ? List.of() : jdSkills);
        return new CoverageResult(requiredHigh, List.of(), requiredHigh, List.of(), 0, 0, requiredHigh.isEmpty());
    }

    /**
     * 尚未达到最少有效回答次数时不允许按覆盖完成自动结束，此处只表达"覆盖是否完整"。
     */
    public boolean hasUncoveredHighSkills() {
        return !uncoveredHighSkills.isEmpty();
    }

}
