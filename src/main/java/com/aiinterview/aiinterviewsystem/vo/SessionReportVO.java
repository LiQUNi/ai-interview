package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 会话评估报告 VO。
 * 总分与五维度分由后端计算（公式见 ScoreCalculator），
 * 技能分由单题分聚合（可复算），证据引用可追溯到消息。
 */
@Data
public class SessionReportVO {

    private Long sessionId;

    private Long userId;

    /**
     * 总分（后端加权计算，2位小数）
     */
    private BigDecimal totalScore;

    /**
     * 五维度评分（固定顺序：技术深度/问题解决/项目真实性/沟通表达/JD匹配）
     */
    private List<DimensionScoreVO> dimensionScores;

    /**
     * 技能表现（skill.score 为后端聚合）
     */
    private List<SkillPerformanceVO> skillPerformance;

    /**
     * JD 匹配情况
     */
    private JdMatchVO jdMatch;

    private String overallComment;

    private List<String> strengths;

    private List<String> weaknesses;

    private List<String> suggestions;

    /**
     * 报告引用的 ANALYSIS 消息ID
     */
    private List<Long> evidenceRefs;

    /**
     * 技能覆盖摘要（与面试结束判定同一口径：只统计 JD 中的 high 技能，覆盖来自有效三元组）。
     *
     * <p>历史报告（覆盖摘要上线前生成）为 null —— 前端必须显示"历史报告未记录"，
     * 不得把"没有记录"当成"已全部覆盖"。
     */
    private CoverageVO coverage;

    /**
     * AI 综合弱项的结构化来源关联（F11-1）。
     *
     * <p>每个条目把一条 AI 综合弱项关联到本场有效回答的 ANALYSIS 消息ID
     * （与 {@code answer_score.message_id} 一致）。来源已由后端校验：
     * 跨用户、跨 session、链路不完整、无评分的 ID 不会出现在这里。
     *
     * <p>历史报告（本字段上线前生成）为 {@code null}，表示"未记录"；
     * 新报告没有任何有效来源时为 {@code []}，表示"已记录但无来源"。
     * 本组不提供前端来源查看入口，字段仅供后续阶段与接口兼容使用。
     */
    private List<WeaknessSourceVO> weaknessSources;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    @Data
    public static class CoverageVO {
        /**
         * 本场要求覆盖的 high 技能（JD 原始名，JD 顺序）
         */
        private List<String> requiredHighSkills;

        /**
         * 已覆盖的 high 技能
         */
        private List<String> coveredHighSkills;

        /**
         * 未覆盖的 high 技能（手动结束/达到上限结束时通常非空）
         */
        private List<String> uncoveredHighSkills;

        /**
         * 已形成有效三元组的全部技能（含非 high）
         */
        private List<String> coveredSkills;

        /**
         * 有效回答次数（通过全部三元组校验的回答数）
         */
        private Integer validAnswerCount;

        /**
         * 是否已覆盖全部 high 技能
         */
        private Boolean complete;

    }

    @Data
    public static class DimensionScoreVO {
        /**
         * 维度键：technicalDepth / problemSolving / projectAuthenticity / communication / jdFit
         */
        private String dimension;

        private BigDecimal score;

        private String explanation;

    }

    @Data
    public static class SkillPerformanceVO {

        private String skill;

        private BigDecimal score;

        private String comment;

    }

    @Data
    public static class JdMatchVO {

        private BigDecimal score;

        private String comment;

    }

    /**
     * 弱项来源关联条目（F11-1）：一条 AI 综合弱项 → 若干条已校验的 ANALYSIS 消息ID。
     */
    @Data
    public static class WeaknessSourceVO {

        private String weakness;

        /**
         * 来源消息ID（与 answer_score.message_id 一致，已去重、已剔除无效ID）
         */
        private List<Long> sourceMessageIds;

    }

}
