package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

/**
 * 报告生成任务状态 VO（生成接口与状态查询接口共用）。
 * reportStatus 语义与 interview_session.report_status 一致：
 * 0未生成 / 1生成中 / 2已生成 / 3生成失败。
 *
 * report 仅在 status=2 时非空；reportErrorMessage 仅在 status=3 时为
 * 固定安全摘要（不含异常原文），其余状态为 null。
 */
@Data
public class SessionReportStatusVO {

    private Long sessionId;

    /** 0未生成 / 1生成中 / 2已生成 / 3生成失败 */
    private Integer reportStatus;

    /** 失败安全摘要（status=3 时非空，固定文案） */
    private String reportErrorMessage;

    /** 完整报告（status=2 时非空） */
    private SessionReportVO report;

}
