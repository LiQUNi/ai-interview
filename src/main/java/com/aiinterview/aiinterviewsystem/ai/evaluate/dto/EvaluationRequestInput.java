package com.aiinterview.aiinterviewsystem.ai.evaluate.dto;

import lombok.Data;

import java.util.List;

/**
 * 综合评分 Prompt 的结构化输入（由评估组装器构建）。
 * 只发送评分所需信息：逐题的问题/回答/分析摘要与证据、JD 要求与技能重要程度、简历相关证据、
 * 项目真实性核验材料，避免携带无关上下文。
 *
 * <p>注意：项目材料状态（{@code ProjectMaterialStatus}）是后端策略输入，
 * <b>不</b>属于本 DTO，不会随评分上下文发送给模型（见 {@code EvaluationAssembly}）。
 */
@Data
public class EvaluationRequestInput {

    /**
     * 岗位名称
     */
    private String position;

    /**
     * JD 技能及重要程度（决定 JD 匹配维度）
     */
    private List<JdSkillRef> jdSkills;

    /**
     * 岗位要求列表（整场维度评价与 overallComment 使用；不得作为某一道题的评分依据）
     */
    private List<String> jdRequirements;

    /**
     * 项目真实性核验材料（审计 F-05）：已规范化、排序、限数量与限长度。
     *
     * <p>只含 name / description / highlights / responsibilities，不含 techStack；
     * 与逐题的 {@code relatedResumeEvidence}（按技能过滤）不是同一份数据。
     */
    private List<ProjectMaterial> projectMaterials;

    /**
     * 候选人的可评分回答条目（按面试时间顺序）
     */
    private List<AnswerItem> answers;

    @Data
    public static class JdSkillRef {

        private String name;

        private String importance;

    }

    /**
     * 单条可评分回答：问题、回答、阶段 4 的 ANALYSIS 结构化结果、
     * 该技能的 JD 要求与简历相关证据。
     */
    @Data
    public static class AnswerItem {

        /**
         * ANALYSIS 消息ID（AI 输出的 messageId 必须与之严格一致）
         */
        private Long messageId;

        private String skill;

        /**
         * 问题层级 L1-L5
         */
        private String questionLevel;

        /**
         * 问题类型：CONCEPT/PRINCIPLE/PROJECT/SCENARIO/DEPTH
         */
        private String questionType;

        /**
         * 问题原文
         */
        private String question;

        /**
         * 回答原文
         */
        private String answer;

        /**
         * 阶段 4 分析摘要
         */
        private String answerSummary;

        /**
         * 回答实际体现的能力层级 L1-L5
         */
        private String capabilityLevel;

        /**
         * 证据充分性：INSUFFICIENT/PARTIAL/SUFFICIENT
         */
        private String evidenceSufficiency;

        /**
         * 阶段 4 分析提取的证据点
         */
        private List<String> evidence;

        /**
         * 阶段 4 分析的亮点
         */
        private List<String> strengths;

        /**
         * 阶段 4 分析的缺口
         */
        private List<String> gaps;

        /**
         * JD 中<b>当前技能</b>的要求（技能级裁剪：只含明确提到当前技能的岗位要求条目，
         * 无匹配时留空，不回退为全部岗位要求）
         */
        private String jdSkillRequirement;

        /**
         * 简历中与该技能相关的可验证证据
         */
        private List<String> relatedResumeEvidence;

    }

}
