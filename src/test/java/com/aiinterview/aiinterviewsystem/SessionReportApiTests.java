package com.aiinterview.aiinterviewsystem;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 报告接口集成测试：完整评分链路、加权总分、技能聚合、幂等、
 * AI 失败重试、AI 输出非法拒绝、旧会话与零回答拒绝。
 */
class SessionReportApiTests extends BaseFlowTest {

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    @Autowired
    private ResumeAnalysisMapper resumeAnalysisMapper;

    // ==================== 完整链路 ====================

    @Test
    void fullInterview_reportGenerated_scoresSummaryAndSessionScore() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        // 维度分 8/7/6/5/4 → 总分 8*0.3+7*0.25+6*0.2+5*0.1+4*0.15 = 6.45
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("6.0"), new BigDecimal("7.5"), new BigDecimal("8.0")),
                List.of(new BigDecimal("8.0"), new BigDecimal("7.0"), new BigDecimal("6.0"),
                        new BigDecimal("5.0"), new BigDecimal("4.0"))));

        // 同步执行器（测试）：任务在请求线程内完成，生成接口返回最终状态 + 完整报告
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.sessionId").value(Long.valueOf(sessionId)))
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                .andExpect(jsonPath("$.data.report.totalScore").value(6.45))
                .andExpect(jsonPath("$.data.report.dimensionScores.length()").value(5))
                .andExpect(jsonPath("$.data.report.dimensionScores[0].dimension").value("technicalDepth"))
                .andExpect(jsonPath("$.data.report.dimensionScores[0].score").value(8.0))
                .andExpect(jsonPath("$.data.report.dimensionScores[4].dimension").value("jdFit"))
                .andExpect(jsonPath("$.data.report.dimensionScores[4].score").value(4.0))
                // 技能分 = 单题分平均：Java (6.0+7.5)/2 = 6.8，MySQL 8.0
                .andExpect(jsonPath("$.data.report.skillPerformance.length()").value(2))
                .andExpect(jsonPath("$.data.report.skillPerformance[0].skill").value("Java"))
                .andExpect(jsonPath("$.data.report.skillPerformance[0].score").value(6.8))
                .andExpect(jsonPath("$.data.report.skillPerformance[1].skill").value("MySQL"))
                .andExpect(jsonPath("$.data.report.skillPerformance[1].score").value(8.0))
                .andExpect(jsonPath("$.data.report.jdMatch.score").value(4.0))
                .andExpect(jsonPath("$.data.report.evidenceRefs.length()").value(3))
                .andExpect(jsonPath("$.data.report.overallComment").isNotEmpty());

        // interview_session.score 与报告总分一致
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(new BigDecimal("6.45"), session.getScore());
        // 任务状态：0 → 1 → 2，错误摘要清空
        assertEquals(2, session.getReportStatus());
        assertNull(session.getReportErrorMessage());

        // GET /report 与生成结果一致
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.totalScore").value(6.45));

        // GET /scores：3 条，messageId 指向 ANALYSIS 消息，可追溯
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/scores")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].messageId").value(ids.get(0)))
                .andExpect(jsonPath("$.data[0].score").value(6.0))
                .andExpect(jsonPath("$.data[0].confidence").value(0.9))
                .andExpect(jsonPath("$.data[1].score").value(7.5))
                .andExpect(jsonPath("$.data[2].score").value(8.0));

        assertEquals(3, answerScoreMapper.selectCount(
                new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getSessionId, Long.valueOf(sessionId))));
        assertEquals(1, sessionSummaryMapper.selectCount(
                new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));
    }

    @Test
    void reportTwice_idempotent_noSecondAiCall_noDoubleWrite() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0")),
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
                        new BigDecimal("6.0"), new BigDecimal("6.0"))));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 清空 AI 队列：若第二次调用再次请求 AI 会因空响应失败 → 成功即证明未重复调用
        fakeChatModel.reset();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                .andExpect(jsonPath("$.data.report.totalScore").value(6.0));

        assertEquals(3, answerScoreMapper.selectCount(
                new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getSessionId, Long.valueOf(sessionId))));
        assertEquals(1, sessionSummaryMapper.selectCount(
                new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));
        // 幂等返回不改变任务状态（历史回填为 2 的会话同样幂等）
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(2, session.getReportStatus());
        assertNull(session.getReportErrorMessage());
    }

    // ==================== 状态与可评分性校验 ====================

    @Test
    void report_initSession_rejected() throws Exception {
        String sessionId = createSession();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("面试尚未结束")));
        // 前置校验失败不污染任务状态
        assertEquals(0, interviewSessionMapper.selectById(Long.valueOf(sessionId)).getReportStatus());
    }

    @Test
    void report_waitAnswerSession_rejected() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("面试尚未结束")));
    }

    @Test
    void report_zeroAnswerSession_rejected() throws Exception {
        String sessionId = createSession();
        endSession(sessionId);
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("没有可评分的回答记录")));
        // 前置校验失败不污染任务状态
        assertEquals(0, interviewSessionMapper.selectById(Long.valueOf(sessionId)).getReportStatus());
    }

    @Test
    void report_legacyStyleMessages_rejected() throws Exception {
        // 阶段 2 旧消息（全部 QUESTION 语义）不可评分
        String sessionId = createSession();
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < 3; i++) {
            InterviewMessage message = new InterviewMessage();
            message.setSessionId(Long.valueOf(sessionId));
            message.setRole(i % 2 == 0 ? "USER" : "AI");
            message.setMessageType("QUESTION");
            message.setContent("旧消息" + i);
            message.setCreateTime(now);
            interviewMessageMapper.insert(message);
        }
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        session.setStatus("END");
        session.setEndTime(now);
        interviewSessionMapper.updateById(session);

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("结构异常")));
    }

    @Test
    void report_answerWithoutAnalysis_rejected() throws Exception {
        String sessionId = createSession();
        LocalDateTime now = LocalDateTime.now();
        InterviewMessage question = new InterviewMessage();
        question.setSessionId(Long.valueOf(sessionId));
        question.setRole("AI");
        question.setMessageType("QUESTION");
        question.setSkill("Java");
        question.setLevel("L3");
        question.setContent("问题");
        question.setCreateTime(now);
        interviewMessageMapper.insert(question);
        InterviewMessage answer = new InterviewMessage();
        answer.setSessionId(Long.valueOf(sessionId));
        answer.setRole("USER");
        answer.setMessageType("ANSWER");
        answer.setContent("回答");
        answer.setCreateTime(now);
        interviewMessageMapper.insert(answer);
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        session.setStatus("END");
        session.setEndTime(now);
        interviewSessionMapper.updateById(session);

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("缺少对应分析记录")));
    }

    @Test
    void report_sessionNotFound_rejected() throws Exception {
        mockMvc.perform(authorized(post("/interview-sessions/999999/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void getReport_beforeGeneration_rejected() throws Exception {
        String sessionId = createSession();
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("尚未生成报告")));
    }

    @Test
    void getScores_beforeGeneration_returnsEmpty() throws Exception {
        String sessionId = createSession();
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/scores")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ==================== 生成权与任务状态 ====================

    @Test
    void report_claimConflict_noAiCall() throws Exception {
        // 模拟另一请求已抢占生成权：直接置 1
        String sessionId = runInterviewToEnd();
        fakeChatModel.reset();
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        session.setReportStatus(1);
        interviewSessionMapper.updateById(session);

        // 重复请求返回真实的当前状态（生成中），不报错、不重复执行 AI 评分
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        // 未获取生成权：不得调用 AI、不得写入报告，状态不被触碰
        assertEquals(0, fakeChatModel.getCallCount());
        InterviewSession after = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(1, after.getReportStatus());
        assertNull(after.getReportErrorMessage());
        assertEquals(0, sessionSummaryMapper.selectCount(
                new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));
        assertEquals(0, answerScoreMapper.selectCount(
                new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getSessionId, Long.valueOf(sessionId))));
    }

    @Test
    void report_status2WithoutSummary_dataInconsistency() throws Exception {
        // 模拟数据不一致：状态已生成但报告记录缺失——不得误报为"正在生成"
        String sessionId = runInterviewToEnd();
        fakeChatModel.reset();
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        session.setReportStatus(2);
        interviewSessionMapper.updateById(session);

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("系统数据异常，请稍后重试"));

        assertEquals(0, fakeChatModel.getCallCount());
        assertEquals(0, sessionSummaryMapper.selectCount(
                new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));
        assertEquals(0, answerScoreMapper.selectCount(
                new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getSessionId, Long.valueOf(sessionId))));
    }

    @Test
    void report_jdAnalysisMissing_rejected() throws Exception {
        // 前置校验（JD 分析缺失）先于 claim：拒绝且不污染任务状态、不调用 AI
        String sessionId = runInterviewToEnd();
        fakeChatModel.reset();
        jobDescriptionAnalysisMapper.delete(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, jdVersionId));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("尚未完成AI解析")));

        assertEquals(0, fakeChatModel.getCallCount());
        assertEquals(0, interviewSessionMapper.selectById(Long.valueOf(sessionId)).getReportStatus());
        assertEquals(0, sessionSummaryMapper.selectCount(
                new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));
    }

    @Test
    void report_resumeAnalysisMissing_rejected() throws Exception {
        // 前置校验（简历分析缺失）先于 claim：拒绝且不污染任务状态、不调用 AI
        String sessionId = runInterviewToEnd();
        fakeChatModel.reset();
        resumeAnalysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
                .eq(ResumeAnalysis::getResumeId, resumeId));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("尚未完成AI解析")));

        assertEquals(0, fakeChatModel.getCallCount());
        assertEquals(0, interviewSessionMapper.selectById(Long.valueOf(sessionId)).getReportStatus());
        assertEquals(0, sessionSummaryMapper.selectCount(
                new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));
    }

    // ==================== AI 失败与非法输出 ====================

    @Test
    void aiFailure_thenRetrySucceeds_noDirtyData() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);

        fakeChatModel.failWith(new RuntimeException("connection refused"));
        // 同步执行器（测试）：任务在请求线程内失败，生成接口返回失败状态 + 安全摘要
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(3))
                .andExpect(jsonPath("$.data.reportErrorMessage").value("报告生成失败，请稍后重试"));

        // 失败零写入：无评分、无报告、会话分数未变
        assertEquals(0, answerScoreMapper.selectCount(
                new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getSessionId, Long.valueOf(sessionId))));
        assertEquals(0, sessionSummaryMapper.selectCount(
                new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));
        assertNull(interviewSessionMapper.selectById(Long.valueOf(sessionId)).getScore());
        // 任务状态落 3 + 固定安全摘要（RuntimeException → UNEXPECTED 报告专用文案）
        InterviewSession failedSession = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(3, failedSession.getReportStatus());
        assertEquals("报告生成失败，请稍后重试", failedSession.getReportErrorMessage());

        // 重试成功（先清除失败状态，再入队合法响应）
        fakeChatModel.reset();
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("7.0"), new BigDecimal("7.0"), new BigDecimal("7.0")),
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
                        new BigDecimal("6.0"), new BigDecimal("6.0"))));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                .andExpect(jsonPath("$.data.report.totalScore").value(6.0));

        // 3 → 1 → 2：失败任务允许重新生成，成功后旧错误摘要被清空
        InterviewSession retried = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(2, retried.getReportStatus());
        assertNull(retried.getReportErrorMessage());
    }

    // ==================== 任务状态查询接口 ====================

    @Test
    void reportStatusEndpoint_reflectsTaskStates() throws Exception {
        // 0：未生成
        String sessionId = createSession();
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report/status")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.sessionId").value(Long.valueOf(sessionId)))
                .andExpect(jsonPath("$.data.reportStatus").value(0));

        // 1：生成中（模拟另一请求已抢占生成权）
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        session.setReportStatus(1);
        interviewSessionMapper.updateById(session);
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report/status")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        // 3：失败 + 固定安全摘要
        session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        session.setReportStatus(3);
        session.setReportErrorMessage("报告生成失败，请稍后重试");
        interviewSessionMapper.updateById(session);
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report/status")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(3))
                .andExpect(jsonPath("$.data.reportErrorMessage").value("报告生成失败，请稍后重试"));

        // 会话状态非法时状态查询同样拒绝
        mockMvc.perform(authorized(get("/interview-sessions/999999/report/status")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void reportStatusEndpoint_afterGenerated_returnsReport() throws Exception {
        String sessionId = completeSessionWithReport(
                new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"));
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report/status")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                .andExpect(jsonPath("$.data.report.totalScore").value(6.0));
    }

}
