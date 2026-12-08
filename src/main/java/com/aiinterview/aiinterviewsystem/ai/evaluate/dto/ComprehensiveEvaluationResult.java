package com.aiinterview.aiinterviewsystem.ai.evaluate.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * AI 综合评分结构化结果。
 * 只是"评分与评价建议"：最终总分由后端按权重公式计算，
 * messageId 集合与分数范围由后端严格校验，技能分数以后端聚合为准。
 */
@Data
public class ComprehensiveEvaluationResult {

    /**
     * 逐题评分，必须与输入中每个可评分回答一一对应
     */
    @Valid
    @NotNull(message = "answerScores不能为空")
    @NotEmpty(message = "answerScores不能为空")
    private List<AnswerScoreItem> answerScores;

    /**
     * 五维度评分及解释
     */
    @Valid
    @NotNull(message = "dimensionScores不能为空")
    private DimensionScores dimensionScores;

    /**
     * 项目真实性可核验性判定（审计 F-05）：VERIFIABLE / CONTRADICTION / INSUFFICIENT_MATERIAL。
     *
     * <p>允许为 null 或缺失（历史评分 JSON 与旧模型输出都可能是这样），
     * 由后端 {@code ProjectAuthenticityPolicy} 按 INSUFFICIENT_MATERIAL 兜底；
     * 但<b>非法取值</b>必须在此处被拒绝，不得为了兼容而放宽枚举范围。
     */
    @Pattern(regexp = "VERIFIABLE|CONTRADICTION|INSUFFICIENT_MATERIAL",
            message = "projectVerifiability不合法")
    private String projectVerifiability;

    /**
     * 技能表现（skill 必须属于本场面试的技能集合；score 仅作参考，后端聚合为准）
     */
    @Valid
    private List<SkillPerformanceItem> skillPerformance;

    /**
     * JD 匹配情况（score 以后端维度分 jdFit 为准）
     */
    @Valid
    @NotNull(message = "jdMatch不能为空")
    private JdMatchItem jdMatch;

    @NotBlank(message = "overallComment不能为空")
    private String overallComment;

    @Valid
    @NotNull(message = "strengths不能为空")
    private List<@NotBlank(message = "strengths元素不能为空") String> strengths;

    @Valid
    @NotNull(message = "weaknesses不能为空")
    private List<@NotBlank(message = "weaknesses元素不能为空") String> weaknesses;

    /**
     * 弱项来源关联（可选，审计 F11-1）：把 AI 综合弱项关联到本场可评分记录的 messageId。
     *
     * <p>AI 返回的来源 ID 一律不可信，后端只保留"属于当前用户 / 当前 session /
     * 有效 QUESTION→ANSWER→ANALYSIS 链路 / 已写入 answer_score / message_id 对应"的 ID；
     * 字段本身允许缺失（历史模型输出与旧评分 JSON 都没有它），
     * 非法或缺失不影响报告生成。
     *
     * <p><b>刻意不加 jakarta 校验</b>：来源数据不完整不得阻断报告保存（F11-1 业务规则），
     * 空/非法条目由后端 {@code WeaknessSourceResolver} 过滤，而不是让整份评分结果被判结构非法。
     */
    private List<WeaknessSourceItem> weaknessSources;

    @Valid
    @NotNull(message = "suggestions不能为空")
    private List<@NotBlank(message = "suggestions元素不能为空") String> suggestions;

    /**
     * 弱项来源条目：weakness 为弱项文本，sourceMessageIds 为支撑该弱项的 ANALYSIS 消息ID。
     * 字段级不做校验：空白/缺失条目由后端解析器丢弃，不影响报告生成。
     */
    @Data
    public static class WeaknessSourceItem {

        private String weakness;

        /**
         * 允许为空：后端会剔除无效 ID，并在全部无效时丢弃该条目的来源关联
         */
        private List<Long> sourceMessageIds;

    }

    /**
     * 单题评分条目
     */
    @Data
    public static class AnswerScoreItem {

        /**
         * 必须与输入中的 ANALYSIS 消息ID 一致，不得虚构
         */
        @NotNull(message = "answerScore.messageId不能为空")
        private Long messageId;

        @NotNull(message = "answerScore.score不能为空")
        @DecimalMin(value = "1", message = "answerScore.score必须在1-10之间")
        @DecimalMax(value = "10", message = "answerScore.score必须在1-10之间")
        private BigDecimal score;

        @NotNull(message = "answerScore.confidence不能为空")
        @DecimalMin(value = "0", message = "answerScore.confidence必须在0-1之间")
        @DecimalMax(value = "1", message = "answerScore.confidence必须在0-1之间")
        private BigDecimal confidence;

        @NotBlank(message = "answerScore.reasoning不能为空")
        private String reasoning;

        private List<String> strengths;

        private List<String> weaknesses;

        private List<String> evidence;

    }

    /**
     * 单维度评分与解释
     */
    @Data
    public static class DimensionItem {

        @NotNull(message = "dimension.score不能为空")
        @DecimalMin(value = "1", message = "dimension.score必须在1-10之间")
        @DecimalMax(value = "10", message = "dimension.score必须在1-10之间")
        private BigDecimal score;

        @NotBlank(message = "dimension.explanation不能为空")
        private String explanation;

    }

    /**
     * 五维度：技术深度、问题解决能力、项目真实性、沟通表达、JD匹配度
     */
    @Data
    public static class DimensionScores {

        @Valid
        @NotNull(message = "technicalDepth不能为空")
        private DimensionItem technicalDepth;

        @Valid
        @NotNull(message = "problemSolving不能为空")
        private DimensionItem problemSolving;

        @Valid
        @NotNull(message = "projectAuthenticity不能为空")
        private DimensionItem projectAuthenticity;

        @Valid
        @NotNull(message = "communication不能为空")
        private DimensionItem communication;

        @Valid
        @NotNull(message = "jdFit不能为空")
        private DimensionItem jdFit;

    }

    /**
     * 技能表现条目
     */
    @Data
    public static class SkillPerformanceItem {

        @NotBlank(message = "skillPerformance.skill不能为空")
        private String skill;

        /**
         * 可选：技能分参考值；存储时以后端聚合（该技能单题分平均）为准
         */
        private BigDecimal score;

        private String comment;

    }

    /**
     * JD 匹配情况
     */
    @Data
    public static class JdMatchItem {

        @NotNull(message = "jdMatch.score不能为空")
        @DecimalMin(value = "1", message = "jdMatch.score必须在1-10之间")
        @DecimalMax(value = "10", message = "jdMatch.score必须在1-10之间")
        private BigDecimal score;

        private String comment;

    }

}
