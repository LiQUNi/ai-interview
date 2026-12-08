package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 会话评估报告实体：每场面试最多一份（session_id 唯一）。
 * 总分由后端按五维度权重公式计算，与 interview_session.score 保持一致。
 */
@Data
@TableName("session_summary")
public class SessionSummary {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;

    private Long userId;

    /**
     * 总分（后端计算，2位小数）
     */
    private BigDecimal totalScore;

    /**
     * 技术深度 1-10（权重30%）
     */
    private BigDecimal technicalDepthScore;

    /**
     * 问题解决能力 1-10（权重25%）
     */
    private BigDecimal problemSolvingScore;

    /**
     * 项目真实性 1-10（权重20%）
     */
    private BigDecimal projectAuthenticityScore;

    /**
     * 沟通表达 1-10（权重10%）
     */
    private BigDecimal communicationScore;

    /**
     * JD匹配度 1-10（权重15%）
     */
    private BigDecimal jdFitScore;

    /**
     * 五维度解释（JSON 对象，键为维度英文名）
     */
    private String dimensionExplanations;

    /**
     * 技能表现（JSON 数组 [{"skill","score","comment"}]，skill.score 为后端聚合，可复算）
     */
    private String skillPerformance;

    /**
     * JD匹配情况（JSON 对象 {"score","comment"}）
     */
    private String jdMatch;

    /**
     * 总体评价
     */
    private String overallComment;

    /**
     * 主要优势数组（JSON）
     */
    private String strengths;

    /**
     * 主要不足数组（JSON）
     */
    private String weaknesses;

    /**
     * 改进建议数组（JSON）
     */
    private String suggestions;

    /**
     * 报告引用的 ANALYSIS 消息ID数组（JSON）
     */
    private String evidenceRefs;

    /**
     * 技能覆盖摘要（JSON 对象）：
     * {"requiredHighSkills":[],"coveredHighSkills":[],"uncoveredHighSkills":[],
     *  "coveredSkills":[],"validAnswerCount":0,"complete":true}
     *
     * <p>由后端 {@code CoverageAnalyzer} 在生成报告时按"有效三元组"口径计算后落库，
     * 与面试结束判定共用同一套覆盖口径（审计 F-02）。
     * 历史报告（本列上线前生成）为 NULL，前端必须显示"历史报告未记录"，不得当作"覆盖完整"。
     */
    private String coverageSummary;

    /**
     * AI 综合弱项的结构化来源关联（JSON 数组 [{"weakness","sourceMessageIds"}]）。
     *
     * <p>来源只接受本场有效 QUESTION→ANSWER→ANALYSIS 链路且已写入 answer_score 的
     * ANALYSIS 消息ID（后端 {@code WeaknessSourceResolver} 校验）。
     * 历史报告（本列上线前生成）为 NULL，表示"未记录"；
     * 新报告即使没有任何有效来源也写入 {@code []}，两者语义不同，不可混用。
     */
    private String weaknessSources;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
