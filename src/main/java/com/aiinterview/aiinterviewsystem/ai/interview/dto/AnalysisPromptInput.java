package com.aiinterview.aiinterviewsystem.ai.interview.dto;

import lombok.Data;

import java.util.List;

/**
 * 回答分析 Prompt 的结构化输入（由面试上下文组装器构建）。
 *
 * <p><b>上下文边界（审计 F-09）</b>：单题回答分析只允许携带"当前问题 + 当前回答 + 当前技能相关的
 * JD 要求与简历证据"。全局岗位要求列表、其他技能的要求、其他题目的内容、JD 原文一律不进入本输入——
 * 不是在 Prompt 里要求模型"忽略"，而是数据层面根本不给。
 *
 * <p>因此这里<b>没有</b> {@code jdRequirements} 字段：全局要求会直接污染当前题的技术正确性与
 * JD 匹配度判断（典型：Java 题的回答被 MySQL 要求扣分）。
 */
@Data
public class AnalysisPromptInput {

    /**
     * 当前考察技能
     */
    private String currentSkill;

    /**
     * 当前问题所处层级
     */
    private String questionLevel;

    /**
     * 当前问题文本
     */
    private String question;

    /**
     * 用户回答原文
     */
    private String answer;

    /**
     * 当前问题类型（CONCEPT/PRINCIPLE/PROJECT/SCENARIO/DEPTH），来自题目消息的结构化数据；可空
     */
    private String questionType;

    /**
     * 当前问题的出题理由 / 考察意图，来自题目消息的结构化数据；可空
     */
    private String questionIntent;

    /**
     * JD 中<b>当前技能</b>的要求（技能项 + 明确提到该技能的岗位要求条目）。
     * 其他技能的要求不会出现在这里。
     */
    private String jdSkillRequirement;

    /**
     * 简历中与<b>当前技能</b>相关的可验证证据
     */
    private List<String> relatedResumeEvidence;

}
