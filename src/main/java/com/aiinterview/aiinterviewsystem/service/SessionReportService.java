package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.vo.AnswerScoreVO;
import com.aiinterview.aiinterviewsystem.vo.SessionReportStatusVO;
import com.aiinterview.aiinterviewsystem.vo.SessionReportVO;

import java.util.List;

public interface SessionReportService {

    /**
     * 生成评估报告（异步认领，幂等）：仅 END 会话可生成；
     * 已有报告直接返回（reportStatus=2 + 报告内容），不重复调用 AI、不重复累计薄弱点；
     * 成功认领后立即返回 reportStatus=1（生成中），AI 评分在后台线程执行，
     * 调用方通过 {@link #getReportStatus(Long)} 轮询进度。
     * 重复请求返回真实的当前状态，不重复执行 AI 评分。
     */
    SessionReportStatusVO generateReport(Long sessionId);

    /**
     * 查询报告生成任务状态（轮询用）：reportStatus=2 时携带完整报告，
     * =3 时携带固定安全摘要；0/1 仅返回状态。
     */
    SessionReportStatusVO getReportStatus(Long sessionId);

    /**
     * 查询已生成的报告；未生成时抛出业务异常。
     */
    SessionReportVO getReport(Long sessionId);

    /**
     * 查询会话的单题评分列表（未生成报告时返回空列表）。
     */
    List<AnswerScoreVO> getScores(Long sessionId);

}
