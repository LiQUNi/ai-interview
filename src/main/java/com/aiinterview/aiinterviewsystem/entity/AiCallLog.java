package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 调用日志实体：记录一次 AI 调用的场景、模型、Token、耗时与结果。
 * 追加型日志（只插入不更新），由 {@code AiCallLogService} 以独立事务落库。
 *
 * 不保存 Prompt、模型输出或任何业务原文；Token 未知时为 null（不以 0 冒充）。
 */
@Data
@TableName("ai_call_log")
public class AiCallLog {

    /** 调用状态：成功（沿用 job_description_analysis 等表的 1成功 2失败 语义） */
    public static final Integer STATUS_SUCCESS = 1;

    /** 调用状态：失败 */
    public static final Integer STATUS_FAILURE = 2;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 触发调用的登录用户ID */
    private Long userId;

    /** AI 调用场景：JD_ANALYSIS/RESUME_ANALYSIS/QUESTION_GENERATION/ANSWER_ANALYSIS/EVALUATION/PRACTICE_GENERATION */
    private String scene;

    /** Provider：deepseek/ollama/mock */
    private String provider;

    /** 实际模型名称（Mock 等无法获取时为 null） */
    private String model;

    /** 调用状态：1成功 2失败 */
    private Integer status;

    /** 关联业务对象类型：JD_VERSION/RESUME/INTERVIEW_SESSION/WEAK_POINT（无明确对象时为 null） */
    private String businessType;

    /** 关联业务对象ID（businessType 为 null 时同为 null） */
    private Long businessId;

    /** 失败分类（成功时为 null） */
    private String errorType;

    /** 失败信息（服务端截断至 500 字符） */
    private String errorMessage;

    /** 输入Token（未知为 null） */
    private Integer promptTokens;

    /** 输出Token（未知为 null） */
    private Integer completionTokens;

    /** 总Token（未知为 null） */
    private Integer totalTokens;

    /** 调用开始时间 */
    private LocalDateTime startTime;

    /** 调用结束时间（含异常路径） */
    private LocalDateTime endTime;

    /** 记录创建时间 */
    private LocalDateTime createTime;

}
