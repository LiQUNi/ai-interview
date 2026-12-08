package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.mapper.AiCallLogMapper;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
import com.aiinterview.aiinterviewsystem.support.AwaitTestSupport;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 报告异步生成集成测试（真实异步执行器，非事务）：
 * 验证"生成请求在 AI 评分完成前返回生成中状态"、"后台任务最终落定"、
 * "重复请求不重复评分"、"失败/拒绝/校验失败均正确落定"等异步契约。
 *
 * 本类刻意覆盖基类的 @Transactional（NOT_SUPPORTED）并启用真实异步执行器
 * （ai.report.async=true）：异步任务在独立线程提交的数据对测试线程可见；
 * 代价是基类 setUpBase 与流程写入不再自动回滚，由 @AfterEach 按测试用户显式清理。
 * AI 调用进度由 FakeChatModel.blockNextCall 钩子确定性控制（不依赖 sleep）。
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "spring.ai.deepseek.api-key=test-key",
        "ai.report.async=true"})
class SessionReportAsyncApiTests extends BaseFlowTest {

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private InterviewMessageMapper interviewMessageMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private ResumeMapper resumeMapper;

    @Autowired
    private ResumeAnalysisMapper resumeAnalysisMapper;

    @Autowired
    private JobDescriptionMapper jobDescriptionMapper;

    @Autowired
    private JobDescriptionVersionMapper jobDescriptionVersionMapper;

    @Autowired
    private JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    @Autowired
    private UserMapper userMapper;

    @MockitoSpyBean(name = "reportGenerationExecutor")
    private TaskExecutor reportGenerationExecutor;

    /** 跨用户隔离测试注册的第二个用户（NOT_SUPPORTED 下需显式清理） */
    private Long otherUserId;

    /**
     * 显式清理本测试用户产生的全部数据（无 @Transactional 回滚，必须真实删除；
     * 清理逻辑与 AiCallLogIntegrationTests 同模式，只删本用户 id 关联数据）。
     */
    @AfterEach
    void cleanupCommittedData() {
        if (otherUserId != null) {
            aiCallLogMapper.delete(new LambdaQueryWrapper<AiCallLog>().eq(AiCallLog::getUserId, otherUserId));
            userMapper.deleteById(otherUserId);
            otherUserId = null;
        }
        aiCallLogMapper.delete(new LambdaQueryWrapper<AiCallLog>().eq(AiCallLog::getUserId, testUserId));
        answerScoreMapper.delete(new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getUserId, testUserId));
        sessionSummaryMapper.delete(new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getUserId, testUserId));

        List<InterviewSession> sessions = interviewSessionMapper.selectList(
                new LambdaQueryWrapper<InterviewSession>().eq(InterviewSession::getUserId, testUserId));
        if (!sessions.isEmpty()) {
            List<Long> sessionIds = sessions.stream().map(InterviewSession::getId).toList();
            interviewMessageMapper.delete(new LambdaQueryWrapper<InterviewMessage>()
                    .in(InterviewMessage::getSessionId, sessionIds));
            interviewSessionMapper.delete(new LambdaQueryWrapper<InterviewSession>()
                    .in(InterviewSession::getId, sessionIds));
        }

        List<Resume> resumes = resumeMapper.selectList(
                new LambdaQueryWrapper<Resume>().eq(Resume::getUserId, testUserId));
        if (!resumes.isEmpty()) {
            List<Long> resumeIds = resumes.stream().map(Resume::getId).toList();
            resumeAnalysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
                    .in(ResumeAnalysis::getResumeId, resumeIds));
            resumeMapper.delete(new LambdaQueryWrapper<Resume>().in(Resume::getId, resumeIds));
        }

        List<JobDescription> jds = jobDescriptionMapper.selectList(
                new LambdaQueryWrapper<JobDescription>().eq(JobDescription::getUserId, testUserId));
        if (!jds.isEmpty()) {
            List<Long> jdIds = jds.stream().map(JobDescription::getId).toList();
            List<JobDescriptionVersion> versions = jobDescriptionVersionMapper.selectList(
                    new LambdaQueryWrapper<JobDescriptionVersion>()
                            .in(JobDescriptionVersion::getJobDescriptionId, jdIds));
            if (!versions.isEmpty()) {
                List<Long> versionIds = versions.stream().map(JobDescriptionVersion::getId).toList();
                jobDescriptionAnalysisMapper.delete(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .in(JobDescriptionAnalysis::getJobDescriptionVersionId, versionIds));
                jobDescriptionVersionMapper.delete(new LambdaQueryWrapper<JobDescriptionVersion>()
                        .in(JobDescriptionVersion::getId, versionIds));
            }
            jobDescriptionMapper.delete(new LambdaQueryWrapper<JobDescription>()
                    .in(JobDescription::getId, jdIds));
        }

        userMapper.deleteById(testUserId);
    }

    // ==================== 异步核心契约 ====================

    @Test
    void generateReturnsStatus1WhileAiInProgress_thenCompletesToStatus2() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.respondWith(evaluationResponse(ids, sixes(3), sixes(5)));

        CountDownLatch aiEntered = new CountDownLatch(1);
        CountDownLatch releaseAi = new CountDownLatch(1);
        fakeChatModel.blockNextCall(aiEntered, releaseAi);
        try {
            // AI 评分完成前：生成请求立即返回生成中状态，不等待模型完成
            mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.reportStatus").value(1));

            // 后台任务已进入 AI 调用（30s 有界等待），期间状态查询接口返回生成中
            assertTrue(aiEntered.await(30, TimeUnit.SECONDS), "后台任务应在30s内进入AI调用");
            mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report/status")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.reportStatus").value(1));

            // 放行 AI → 后台任务完成报告持久化与状态落定
            releaseAi.countDown();
            AwaitTestSupport.awaitReportStatus(interviewSessionMapper, Long.valueOf(sessionId), 2, 15_000);

            // 状态查询接口：已生成 + 完整报告；报告与评分均已落库
            mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report/status")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.reportStatus").value(2))
                    .andExpect(jsonPath("$.data.report.totalScore").value(6.0));
            mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalScore").value(6.0));
            mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/scores")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(3));
            assertEquals(3, answerScoreCount(sessionId));
            assertEquals(1, summaryCount(sessionId));
            InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
            assertEquals(new BigDecimal("6.00"), session.getScore());
            assertNull(session.getReportErrorMessage());
        } finally {
            // 无条件释放闸门：任何断言失败都不会让后台任务线程挂死
            releaseAi.countDown();
        }
    }

    /**
     * 审计 F-05：材料状态在请求线程的组装阶段算出，必须随 {@code EvaluationAssembly} 传入后台任务，
     * <b>不得</b>在异步线程里重新查询简历推导。
     *
     * <p>构造方式：AI 调用阻塞期间把简历改成"只有项目名称"。
     * 若异步线程重新推导状态，最终会被中性化为 5.0；正确实现沿用请求线程带来的 HAS_MATERIAL，
     * 因此项目真实性分保持 6.0。
     */
    @Test
    void materialStatusComputedBeforeAsyncTask_isCarriedIntoWorkerThread() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.respondWith(evaluationResponse(ids, sixes(3), sixes(5)));

        CountDownLatch aiEntered = new CountDownLatch(1);
        CountDownLatch releaseAi = new CountDownLatch(1);
        fakeChatModel.blockNextCall(aiEntered, releaseAi);
        try {
            mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.reportStatus").value(1));
            assertTrue(aiEntered.await(30, TimeUnit.SECONDS), "后台任务应在30s内进入AI调用");

            // AI 已在后台线程执行；此时抹掉简历项目材料（只留项目名称）
            ResumeAnalysis analysis = resumeAnalysisMapper.selectOne(new LambdaQueryWrapper<ResumeAnalysis>()
                    .eq(ResumeAnalysis::getResumeId, resumeId)
                    .orderByDesc(ResumeAnalysis::getId)
                    .last("LIMIT 1"));
            analysis.setAnalysisResult("""
                    {"summary":"5年后端开发经验的Java工程师","skills":["Java","MySQL"],
                     "experiences":[],"projects":[{"name":"订单系统重构","techStack":["Java"]}],
                     "evidence":[{"skill":"Java","detail":"主导订单系统重构"}]}
                    """);
            resumeAnalysisMapper.updateById(analysis);

            releaseAi.countDown();
            AwaitTestSupport.awaitReportStatus(interviewSessionMapper, Long.valueOf(sessionId), 2, 15_000);

            // 材料状态沿用组装阶段的 HAS_MATERIAL → 真实性分不被中性化，总分仍为 6.0
            mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report/status")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.reportStatus").value(2))
                    .andExpect(jsonPath("$.data.report.totalScore").value(6.0))
                    .andExpect(jsonPath("$.data.report.dimensionScores[2].score").value(6.0));
        } finally {
            releaseAi.countDown();
        }
    }

    @Test
    void repeatRequestWhileGenerating_returnsStatus1_noSecondAiCall() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.respondWith(evaluationResponse(ids, sixes(3), sixes(5)));
        // 面试流程本身产生 6 次 AI 调用，以报告生成前的调用数为基线
        int callsBefore = fakeChatModel.getCallCount();

        CountDownLatch aiEntered = new CountDownLatch(1);
        CountDownLatch releaseAi = new CountDownLatch(1);
        fakeChatModel.blockNextCall(aiEntered, releaseAi);
        try {
            mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.reportStatus").value(1));
            assertTrue(aiEntered.await(30, TimeUnit.SECONDS), "后台任务应在30s内进入AI调用");

            // 生成期间重复点击：返回真实的当前状态，不触发第二次 AI 评分
            mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.reportStatus").value(1));
            assertEquals(callsBefore + 1, fakeChatModel.getCallCount(), "重复请求不得触发第二次 AI 调用");

            releaseAi.countDown();
            AwaitTestSupport.awaitReportStatus(interviewSessionMapper, Long.valueOf(sessionId), 2, 15_000);
            assertEquals(1, summaryCount(sessionId));
            assertEquals(3, answerScoreCount(sessionId));
        } finally {
            releaseAi.countDown();
        }
    }

    @Test
    void aiFailure_landsStatus3_safeSummary_thenRetrySucceeds() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.failWith(new RuntimeException("connection refused"));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        // 后台任务失败：状态落 3 + 固定安全摘要，零写入
        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, Long.valueOf(sessionId), 3, 15_000);
        InterviewSession failed = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(3, failed.getReportStatus());
        assertEquals("报告生成失败，请稍后重试", failed.getReportErrorMessage());
        assertNull(failed.getScore());
        assertEquals(0, answerScoreCount(sessionId));
        assertEquals(0, summaryCount(sessionId));
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report/status")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportStatus").value(3))
                .andExpect(jsonPath("$.data.reportErrorMessage").value("报告生成失败，请稍后重试"));

        // 失败后重试（3 → 1 → 2）：成功后旧错误摘要被清空
        fakeChatModel.reset();
        fakeChatModel.respondWith(evaluationResponse(ids, sixes(3), sixes(5)));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));
        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, Long.valueOf(sessionId), 2, 15_000);
        InterviewSession retried = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(2, retried.getReportStatus());
        assertNull(retried.getReportErrorMessage());
        assertEquals(1, summaryCount(sessionId));
    }

    @Test
    void executorRejected_landsStatus3_noAiCall() throws Exception {
        String sessionId = runInterviewToEnd();
        // 面试流程本身产生 6 次 AI 调用，以报告生成前的调用数为基线
        int callsBefore = fakeChatModel.getCallCount();
        // 模拟线程池满载：提交被拒绝时任务必须落 3，绝不永久停留在生成中
        doThrow(new TaskRejectedException("report executor exhausted"))
                .when(reportGenerationExecutor).execute(any(Runnable.class));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("系统数据异常，请稍后重试"));

        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(3, session.getReportStatus(), "执行器拒绝后状态必须落 3");
        assertEquals("报告生成失败，请稍后重试", session.getReportErrorMessage());
        assertEquals(callsBefore, fakeChatModel.getCallCount(), "任务被拒绝时不得调用 AI");
        assertEquals(0, summaryCount(sessionId));
        assertEquals(0, answerScoreCount(sessionId));
    }

    // ==================== AI 输出校验失败（异步路径） ====================

    @Test
    void aiMissingMessageId_landsStatus3_logRecordsReason() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponse(ids.subList(0, 2), sixes(2), sixes(5)));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        assertValidationFailure(sessionId, "BUSINESS_VALIDATION", "AI 评分结果未通过校验，请重试", "缺失");
    }

    @Test
    void aiDuplicateMessageId_landsStatus3_logRecordsReason() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(customEvaluation(
                List.of(ids.get(0), ids.get(0), ids.get(1)), sixes(3)));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        assertValidationFailure(sessionId, "BUSINESS_VALIDATION", "AI 评分结果未通过校验，请重试", "重复");
    }

    @Test
    void aiUnknownMessageId_landsStatus3_logRecordsReason() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(customEvaluation(
                List.of(ids.get(0), ids.get(1), 999999L), sixes(3)));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        assertValidationFailure(sessionId, "BUSINESS_VALIDATION", "AI 评分结果未通过校验，请重试", "虚构");
    }

    @Test
    void aiOutOfRangeScore_landsStatus3_logRecordsReason() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("11.0")), sixes(5)));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        // 分数范围由 jakarta 格式校验拦截 → STRUCTURE_INVALID
        assertValidationFailure(sessionId, "STRUCTURE_INVALID", "AI 评分结果结构不完整，请重试", "1-10");
    }

    @Test
    void aiMissingDimension_landsStatus3_logRecordsReason() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponseWithoutCommunication(ids));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        // 维度缺失由 jakarta 格式校验拦截 → STRUCTURE_INVALID
        assertValidationFailure(sessionId, "STRUCTURE_INVALID", "AI 评分结果结构不完整，请重试", "communication不能为空");
    }

    // ==================== 状态查询接口隔离 ====================

    @Test
    void reportStatusEndpoint_otherUserSession_rejected() throws Exception {
        String sessionId = createSession();
        String username = "async_other_" + System.nanoTime();
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", username, "password", "123456"))))
                .andExpect(status().isOk());
        MvcResult login = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", username, "password", "123456"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode loginData = jsonMapper.readTree(login.getResponse().getContentAsString()).get("data");
        otherUserId = loginData.get("userId").asLong();
        String otherToken = loginData.get("token").asText();

        mockMvc.perform(get("/interview-sessions/" + sessionId + "/report/status")
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    // ==================== 辅助 ====================

    /**
     * 校验失败落定的通用断言：状态 3 + 固定安全摘要 + 零写入，
     * 具体失败原因保留在 AI 调用日志（error_type + error_message），供排查定位。
     */
    private void assertValidationFailure(String sessionId, String errorType,
                                         String safeSummary, String logMarker) throws Exception {
        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, Long.valueOf(sessionId), 3, 15_000);
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(3, session.getReportStatus());
        assertEquals(safeSummary, session.getReportErrorMessage());
        assertNull(session.getScore());
        assertEquals(0, answerScoreCount(sessionId));
        assertEquals(0, summaryCount(sessionId));

        AiCallLog log = latestEvaluationFailureLog();
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals(errorType, log.getErrorType());
        assertTrue(log.getErrorMessage() != null && log.getErrorMessage().contains(logMarker),
                "失败日志应包含校验原因 [" + logMarker + "]，实际：" + log.getErrorMessage());
    }

    private AiCallLog latestEvaluationFailureLog() {
        return aiCallLogMapper.selectList(new LambdaQueryWrapper<AiCallLog>()
                        .eq(AiCallLog::getUserId, testUserId)
                        .eq(AiCallLog::getScene, "EVALUATION")
                        .eq(AiCallLog::getStatus, AiCallLog.STATUS_FAILURE)
                        .orderByDesc(AiCallLog::getId))
                .stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("应存在 EVALUATION 失败日志"));
    }

    private long summaryCount(String sessionId) {
        return sessionSummaryMapper.selectCount(new LambdaQueryWrapper<SessionSummary>()
                .eq(SessionSummary::getSessionId, Long.valueOf(sessionId)));
    }

    private long answerScoreCount(String sessionId) {
        return answerScoreMapper.selectCount(new LambdaQueryWrapper<AnswerScore>()
                .eq(AnswerScore::getSessionId, Long.valueOf(sessionId)));
    }

    private static List<BigDecimal> sixes(int count) {
        List<BigDecimal> scores = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            scores.add(new BigDecimal("6.0"));
        }
        return scores;
    }

    /**
     * answerScores 的 messageId 列表可自定义（用于重复/虚构场景），其余字段合法。
     */
    private String customEvaluation(List<Long> messageIds, List<BigDecimal> scores) throws Exception {
        List<Map<String, Object>> answerScores = new ArrayList<>();
        for (int i = 0; i < messageIds.size(); i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", messageIds.get(i));
            item.put("score", scores.get(i));
            item.put("confidence", new BigDecimal("0.9"));
            item.put("reasoning", "理由");
            item.put("strengths", List.of());
            item.put("weaknesses", List.of());
            item.put("evidence", List.of());
            answerScores.add(item);
        }
        return buildEvaluation(answerScores, null);
    }

    /**
     * 缺少 communication 维度的评分 JSON。
     */
    private String evaluationResponseWithoutCommunication(List<Long> ids) throws Exception {
        List<Map<String, Object>> answerScores = new ArrayList<>();
        for (Long id : ids) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", id);
            item.put("score", new BigDecimal("6.0"));
            item.put("confidence", new BigDecimal("0.9"));
            item.put("reasoning", "理由");
            item.put("strengths", List.of());
            item.put("weaknesses", List.of());
            item.put("evidence", List.of());
            answerScores.add(item);
        }
        Map<String, Object> dims = new LinkedHashMap<>();
        dims.put("technicalDepth", dim("6.0"));
        dims.put("problemSolving", dim("6.0"));
        dims.put("projectAuthenticity", dim("6.0"));
        dims.put("jdFit", dim("6.0"));
        return buildEvaluation(answerScores, dims);
    }

    private Map<String, Object> dim(String score) {
        Map<String, Object> dim = new LinkedHashMap<>();
        dim.put("score", new BigDecimal(score));
        dim.put("explanation", "依据");
        return dim;
    }

    private String buildEvaluation(List<Map<String, Object>> answerScores, Map<String, Object> dimensionScores)
            throws Exception {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("answerScores", answerScores);
        root.put("dimensionScores", dimensionScores == null ? defaultDims() : dimensionScores);
        root.put("projectVerifiability", "VERIFIABLE");
        root.put("skillPerformance", List.of());
        Map<String, Object> jdMatch = new LinkedHashMap<>();
        jdMatch.put("score", new BigDecimal("6.0"));
        jdMatch.put("comment", "匹配");
        root.put("jdMatch", jdMatch);
        root.put("overallComment", "总体评价");
        root.put("strengths", List.of("优势"));
        root.put("weaknesses", List.of("不足"));
        root.put("suggestions", List.of("建议"));
        return jsonMapper.writeValueAsString(root);
    }

    private Map<String, Object> defaultDims() {
        Map<String, Object> dims = new LinkedHashMap<>();
        dims.put("technicalDepth", dim("6.0"));
        dims.put("problemSolving", dim("6.0"));
        dims.put("projectAuthenticity", dim("6.0"));
        dims.put("communication", dim("6.0"));
        dims.put("jdFit", dim("6.0"));
        return dims;
    }

}
