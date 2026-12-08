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
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.aiinterview.aiinterviewsystem.support.AiTestConfig;
import com.aiinterview.aiinterviewsystem.support.AwaitTestSupport;
import com.aiinterview.aiinterviewsystem.support.FakeChatModel;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 报告生成任务状态的事务边界与日志语义集成测试（真实异步执行器）：
 * 验证"成功事务原子性（成功 CAS 未命中整体回滚）"、"AI 成功但报告持久化失败时
 * 保留成功日志且不新增失败日志"、"失败状态更新异常时报告状态残留生成中（运维边界，
 * 由 OrphanReportTaskRecovery 定时复位）"。
 *
 * 独立提交的证据设计（默认 REQUIRED 的短事务只在调用方无活跃事务时独立提交）：
 * 本类刻意脱离测试事务（NOT_SUPPORTED），后台任务在独立线程上执行——
 * 业务事务回滚（summary/answer_score/score 零写入）与失败状态提交
 * （report_status=3 + 摘要）同时并存，两者只可能分属两个事务，
 * 由此证明失败状态更新由独立短事务提交、未被业务事务回滚波及；
 * 断言全部读取真实数据库行数与字段值（AwaitTestSupport 等待后台任务落定），
 * Mockito 仅用于定点制造故障。
 * 数据由 @AfterEach 按测试创建的 id 精确清理（本类数据真实提交，回滚式清理无效）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ReportGeneratePersistenceTests {

    private static final String JD_ANALYSIS_JSON = """
            {
              "position": "Java后端开发工程师",
              "positionLevel": "中级",
              "skills": [
                {"name": "Java", "importance": "高"}
              ],
              "requirements": ["3年以上Java开发经验"],
              "testDirections": ["Java并发原理"]
            }
            """;

    private static final String RESUME_ANALYSIS_JSON = """
            {
              "summary": "5年后端开发经验的Java工程师",
              "skills": ["Java"],
              "experiences": [{"company": "某公司", "position": "后端工程师", "duration": "2021-2025", "description": "订单系统开发"}],
              "projects": [{"name": "订单系统重构", "description": "重构核心订单链路", "responsibilities": ["设计分库分表方案"], "techStack": ["Java"], "highlights": ["QPS提升3倍"]}],
              "evidence": [{"skill": "Java", "detail": "主导订单系统重构"}]
            }
            """;

    private static final String QUESTION_STRUCTURED = """
            {"currentSkill":"Java","capabilityLevel":"L2","questionType":"PROJECT","reason":"从简历项目切入"}
            """;

    private static final String ANALYSIS_STRUCTURED = """
            {"currentSkill":"Java","capabilityLevel":"L2","answerSummary":"回答摘要","evidence":[],"evidenceSufficiency":"SUFFICIENT","strengths":[],"gaps":[],"suggestedNextAction":"FOLLOW_UP","followUpDirection":null,"nextSkill":null,"nextLevel":null}
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FakeChatModel fakeChatModel;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private JobDescriptionMapper jobDescriptionMapper;

    @Autowired
    private JobDescriptionVersionMapper jobDescriptionVersionMapper;

    @Autowired
    private JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    @Autowired
    private ResumeMapper resumeMapper;

    @Autowired
    private ResumeAnalysisMapper resumeAnalysisMapper;

    @MockitoSpyBean
    private InterviewSessionMapper interviewSessionMapper;

    @MockitoSpyBean
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private InterviewMessageMapper interviewMessageMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private Long testUserId;

    private Long jobDescriptionId;

    private Long jdVersionId;

    private Long resumeId;

    private Long sessionId;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        String username = "report_persist_test_" + System.nanoTime();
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
        token = loginData.get("token").asText();
        testUserId = loginData.get("userId").asLong();

        LocalDateTime now = LocalDateTime.now();

        JobDescription jd = new JobDescription();
        jd.setUserId(testUserId);
        jd.setCreateTime(now);
        jd.setUpdateTime(now);
        jobDescriptionMapper.insert(jd);
        jobDescriptionId = jd.getId();

        JobDescriptionVersion version = new JobDescriptionVersion();
        version.setJobDescriptionId(jobDescriptionId);
        version.setVersion(1);
        version.setTitle("Java后端开发工程师");
        version.setContent("JD原文");
        version.setStatus(2);
        version.setCreateTime(now);
        version.setUpdateTime(now);
        jobDescriptionVersionMapper.insert(version);
        jdVersionId = version.getId();

        JobDescriptionAnalysis jdAnalysis = new JobDescriptionAnalysis();
        jdAnalysis.setJobDescriptionVersionId(jdVersionId);
        jdAnalysis.setStatus(1);
        jdAnalysis.setAnalysisResult(JD_ANALYSIS_JSON);
        jdAnalysis.setModelName("test-model");
        jdAnalysis.setCreateTime(now);
        jdAnalysis.setUpdateTime(now);
        jobDescriptionAnalysisMapper.insert(jdAnalysis);

        Resume resume = new Resume();
        resume.setUserId(testUserId);
        resume.setContent("张三的简历原文");
        resume.setStatus(0);
        resume.setCreateTime(now);
        resume.setUpdateTime(now);
        resumeMapper.insert(resume);
        resumeId = resume.getId();

        ResumeAnalysis resumeAnalysis = new ResumeAnalysis();
        resumeAnalysis.setResumeId(resumeId);
        resumeAnalysis.setStatus(1);
        resumeAnalysis.setAnalysisResult(RESUME_ANALYSIS_JSON);
        resumeAnalysis.setModelName("test-model");
        resumeAnalysis.setCreateTime(now);
        resumeAnalysis.setUpdateTime(now);
        resumeAnalysisMapper.insert(resumeAnalysis);

        InterviewSession session = new InterviewSession();
        session.setUserId(testUserId);
        session.setJobDescriptionVersionId(jdVersionId);
        session.setResumeId(resumeId);
        session.setStatus("END");
        session.setEndTime(now);
        session.setCreateTime(now);
        session.setUpdateTime(now);
        interviewSessionMapper.insert(session);
        sessionId = session.getId();

        // 三轮完整的 QUESTION/ANSWER/ANALYSIS 消息（ANALYSIS 结构化数据必须可反序列化）
        for (int round = 1; round <= 3; round++) {
            insertRound(round, now.plusMinutes(round));
        }
    }

    private void insertRound(int round, LocalDateTime time) {
        InterviewMessage question = new InterviewMessage();
        question.setSessionId(sessionId);
        question.setRole("AI");
        question.setMessageType("QUESTION");
        question.setSkill("Java");
        question.setLevel("L2");
        question.setContent("第" + round + "题：请介绍你项目中的Java并发实践");
        question.setStructuredData(QUESTION_STRUCTURED);
        question.setCreateTime(time);
        interviewMessageMapper.insert(question);

        InterviewMessage answer = new InterviewMessage();
        answer.setSessionId(sessionId);
        answer.setRole("USER");
        answer.setMessageType("ANSWER");
        answer.setContent("第" + round + "轮回答内容");
        answer.setCreateTime(time.plusSeconds(1));
        interviewMessageMapper.insert(answer);

        InterviewMessage analysis = new InterviewMessage();
        analysis.setSessionId(sessionId);
        analysis.setRole("AI");
        analysis.setMessageType("ANALYSIS");
        analysis.setSkill("Java");
        analysis.setLevel("L2");
        analysis.setContent("第" + round + "轮回答摘要");
        analysis.setStructuredData(ANALYSIS_STRUCTURED);
        analysis.setCreateTime(time.plusSeconds(2));
        interviewMessageMapper.insert(analysis);
    }

    /**
     * 只清理本测试创建的用户及其 id 关联数据，绝不触碰既有数据。
     * 本类数据已真实提交，必须真实删除，不能依赖事务回滚。
     */
    @AfterEach
    void tearDown() {
        if (sessionId != null) {
            answerScoreMapper.delete(new LambdaQueryWrapper<AnswerScore>()
                    .eq(AnswerScore::getSessionId, sessionId));
            sessionSummaryMapper.delete(new LambdaQueryWrapper<SessionSummary>()
                    .eq(SessionSummary::getSessionId, sessionId));
            interviewMessageMapper.delete(new LambdaQueryWrapper<InterviewMessage>()
                    .eq(InterviewMessage::getSessionId, sessionId));
            interviewSessionMapper.deleteById(sessionId);
        }
        if (resumeId != null) {
            resumeAnalysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
                    .eq(ResumeAnalysis::getResumeId, resumeId));
            resumeMapper.deleteById(resumeId);
        }
        if (jdVersionId != null) {
            jobDescriptionAnalysisMapper.delete(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                    .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, jdVersionId));
            jobDescriptionVersionMapper.deleteById(jdVersionId);
        }
        if (jobDescriptionId != null) {
            jobDescriptionMapper.deleteById(jobDescriptionId);
        }
        if (testUserId != null) {
            // AI 调用日志由 REQUIRES_NEW 独立提交，统一经测试清理组件在独立事务中删除
            aiCallLogTestCleaner.deleteForUser(testUserId);
            userMapper.deleteById(testUserId);
        }
    }

    @Test
    void successCasMiss_rollsBackAllReportWrites() throws Exception {
        // 成功 CAS 未命中（模拟状态被并发改变）：报告/评分/会话总分必须随事务整体回滚，
        // 失败状态由独立短事务提交为 3 + 保存失败摘要；
        // 后台任务内"业务回滚 + 状态提交"并存，证明两者分属两个事务
        doReturn(0).when(interviewSessionMapper).markReportSuccess(any(), any());
        fakeChatModel.respondWith(evaluationJson(analysisMessageIds()));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 3, 15_000);
        assertEquals(0, summaryCount(), "报告记录必须随成功事务回滚");
        assertEquals(0, answerScoreCount(), "评分记录必须随成功事务回滚");
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertNull(session.getScore(), "会话总分必须随成功事务回滚");
        assertEquals(3, session.getReportStatus(), "失败状态必须由独立短事务提交");
        assertEquals("报告保存失败，请稍后重试", session.getReportErrorMessage());
        // AI 调用成功：成功日志保留，不新增失败日志
        assertEquals(1, countLogs(AiCallLog.STATUS_SUCCESS));
        assertEquals(0, countLogs(AiCallLog.STATUS_FAILURE));
    }

    @Test
    void reportPersistFailure_keepsSuccessLogNoFailureLog() throws Exception {
        // 报告记录插入失败（数据库写入层异常）：AI 已成功，
        // 保留成功日志、不新增失败日志；任务进入 3 + 保存失败摘要
        doThrow(new RuntimeException("simulated summary insert failure")).when(sessionSummaryMapper)
                .insert(any(SessionSummary.class));
        fakeChatModel.respondWith(evaluationJson(analysisMessageIds()));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 3, 15_000);
        assertEquals(0, summaryCount());
        assertEquals(0, answerScoreCount());
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertNull(session.getScore());
        assertEquals(3, session.getReportStatus());
        assertEquals("报告保存失败，请稍后重试", session.getReportErrorMessage());
        assertEquals(1, countLogs(AiCallLog.STATUS_SUCCESS));
        assertEquals(0, countLogs(AiCallLog.STATUS_FAILURE));
    }

    @Test
    void failureStatusUpdateError_propagatesOriginalException() throws Exception {
        // 失败状态更新本身异常：后台任务只记录服务端错误，
        // 报告状态停留在生成中（运维边界，由 OrphanReportTaskRecovery 定时复位）；
        // 以失败日志落库为后台任务结束信号，再断言状态残留
        doThrow(new RuntimeException("mark-report-failed-db-error")).when(interviewSessionMapper)
                .markReportFailed(any(), any(), any());
        fakeChatModel.failWith(new RuntimeException("connection refused"));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(1));

        AwaitTestSupport.awaitTrue(() -> countLogs(AiCallLog.STATUS_FAILURE) == 1, 15_000,
                "EVALUATION 失败日志应落库 1 条（后台任务结束信号）");
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertEquals(1, session.getReportStatus(), "失败状态更新异常时报告状态残留生成中（运维边界）");
        assertNull(session.getReportErrorMessage());
        assertEquals(0, summaryCount());
        assertEquals(0, answerScoreCount());
        // AI 调用失败：按现有机制记录失败日志
        assertEquals(1, countLogs(AiCallLog.STATUS_FAILURE));
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    private List<Long> analysisMessageIds() {
        return interviewMessageMapper.selectList(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, sessionId)
                                .eq(InterviewMessage::getMessageType, "ANALYSIS")
                                .orderByAsc(InterviewMessage::getId))
                .stream()
                .map(InterviewMessage::getId)
                .toList();
    }

    /**
     * 组装一份完整合法的综合评分 JSON：逐题 6.0 分、五维度均 6.0 → 总分 6.00。
     */
    private String evaluationJson(List<Long> messageIds) throws Exception {
        List<Map<String, Object>> answerScores = new ArrayList<>();
        for (Long id : messageIds) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", id);
            item.put("score", new BigDecimal("6.0"));
            item.put("confidence", new BigDecimal("0.9"));
            item.put("reasoning", "根据回答中的证据评分");
            item.put("strengths", List.of("表达清晰"));
            item.put("weaknesses", List.of("细节不足"));
            item.put("evidence", List.of("回答证据点"));
            answerScores.add(item);
        }
        Map<String, Object> dims = new LinkedHashMap<>();
        for (String key : List.of("technicalDepth", "problemSolving", "projectAuthenticity", "communication", "jdFit")) {
            Map<String, Object> dim = new LinkedHashMap<>();
            dim.put("score", new BigDecimal("6.0"));
            dim.put("explanation", "维度评分依据");
            dims.put(key, dim);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("answerScores", answerScores);
        root.put("dimensionScores", dims);
        root.put("projectVerifiability", "VERIFIABLE");
        root.put("skillPerformance", List.of());
        Map<String, Object> jdMatch = new LinkedHashMap<>();
        jdMatch.put("score", new BigDecimal("6.0"));
        jdMatch.put("comment", "整体与JD匹配");
        root.put("jdMatch", jdMatch);
        root.put("overallComment", "总体表现中等，技术基础尚可");
        root.put("strengths", List.of("基础概念清楚"));
        root.put("weaknesses", List.of("原理深度不足"));
        root.put("suggestions", List.of("加强原理学习"));
        return jsonMapper.writeValueAsString(root);
    }

    private long summaryCount() {
        return sessionSummaryMapper.selectCount(new LambdaQueryWrapper<SessionSummary>()
                .eq(SessionSummary::getSessionId, sessionId));
    }

    private long answerScoreCount() {
        return answerScoreMapper.selectCount(new LambdaQueryWrapper<AnswerScore>()
                .eq(AnswerScore::getSessionId, sessionId));
    }

    private long countLogs(Integer status) {
        return aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getUserId, testUserId)
                .eq(AiCallLog::getScene, "EVALUATION")
                .eq(AiCallLog::getStatus, status));
    }

}
