package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 简历详情（含原始文本与最新一次分析结果）。
 */
@Data
public class ResumeDetailVO {

    private Long id;

    private Long userId;

    private String content;

    /**
     * AI 分析状态：0待解析 1解析中 2解析完成 3解析失败
     */
    private Integer status;

    /**
     * AI 解析失败原因（固定安全摘要，不含异常原文）；非失败状态为空。
     * 供后续前端任务展示失败提示使用。
     */
    private String errorMessage;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private ResumeAnalysisVO latestAnalysis;

}
