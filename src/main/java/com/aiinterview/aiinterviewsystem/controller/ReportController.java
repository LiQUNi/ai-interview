package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.service.SessionReportService;
import com.aiinterview.aiinterviewsystem.vo.AnswerScoreVO;
import com.aiinterview.aiinterviewsystem.vo.SessionReportStatusVO;
import com.aiinterview.aiinterviewsystem.vo.SessionReportVO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 评估报告接口：
 * - POST /interview-sessions/{id}/report        生成报告（异步认领，幂等，仅 END 会话）
 * - GET  /interview-sessions/{id}/report/status 查询报告生成任务状态（前端轮询用）
 * - GET  /interview-sessions/{id}/report        查询报告
 * - GET  /interview-sessions/{id}/scores        查询单题评分
 */
@RestController
@RequestMapping("/interview-sessions")
public class ReportController {

    private final SessionReportService sessionReportService;

    public ReportController(SessionReportService sessionReportService) {
        this.sessionReportService = sessionReportService;
    }

    @PostMapping("/{id}/report")
    public Result<SessionReportStatusVO> generateReport(@PathVariable Long id) {
        return Result.success(sessionReportService.generateReport(id));
    }

    @GetMapping("/{id}/report/status")
    public Result<SessionReportStatusVO> getReportStatus(@PathVariable Long id) {
        return Result.success(sessionReportService.getReportStatus(id));
    }

    @GetMapping("/{id}/report")
    public Result<SessionReportVO> getReport(@PathVariable Long id) {
        return Result.success(sessionReportService.getReport(id));
    }

    @GetMapping("/{id}/scores")
    public Result<List<AnswerScoreVO>> getScores(@PathVariable Long id) {
        return Result.success(sessionReportService.getScores(id));
    }

}
