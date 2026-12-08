package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.evaluate.InterviewEvaluationAiService;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.EvaluationRequestInput;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 报告生成权竞争并发测试（确定性时序，真实异步执行器）：
 * 第一个请求通过生成权 CAS（report_status=1 真实提交）后提交后台任务，
 * 立即返回生成中状态；后台任务阻塞在 AI 综合评分内；
 * 第二个请求同步发起，必然因生成权冲突返回当前状态（生成中=1）且不触发模型调用；
 * 放行第一个请求后后台任务正常完成生成（状态 2）。
 *
 * 时序由测试主线程完全控制（不依赖调度偶然性）：
 * - @MockitoSpyBean 的 doAnswer 闸门把后台任务停在 claim 之后、真实模型调用之前；
 * - 主线程在中程断言 report_status=1 已真实提交（本类无测试事务）后才发起第二个请求；
 * - 所有等待均带 30s/60s 超时，finally 无条件释放闸门并关闭线程池，测试不会挂死。
 * 模型调用计数仅作辅助证据；EVALUATION 调用日志恰 1 条是数据库级证据。
 *
 * 注意：本类刻意不继承 @Transactional 的 BaseFlowTest——
 * 事务测试包装下测试线程插入的数据对 HTTP 请求线程（不同连接）不可见，
 * 并发测试必须在真实提交的数据上运行。
 * 每条测试自建独立的用户/会话数据，@AfterEach 按 id 精确清理，不触碰既有数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
class ReportGenerateConcurrencyTests {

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

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private InterviewMessageMapper interviewMessageMapper;

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    @MockitoSpyBean
    private InterviewEvaluationAiService evaluationAiService;

    private Long testUserId;

    private Long jobDescriptionId;

    private Long jdVersionId;

    private Long resumeId;

    private Long sessionId;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        String username = "report_concurrency_test_" + System.nanoTime();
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
    void report_concurrentRequests_winnerBlocksInAi_loserGetsConflict() throws Exception {
        fakeChatModel.respondWith(evaluationJson(analysisMessageIds()));

        CountDownLatch aiEntered = new CountDownLatch(1);
        CountDownLatch releaseAi = new CountDownLatch(1);
        doAnswer(invocation -> {
            aiEntered.countDown();
            if (!releaseAi.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("AI 调用释放超时（测试时序异常）");
            }
            return invocation.callRealMethod();
        }).when(evaluationAiService).evaluate(any(EvaluationRequestInput.class));

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<JsonNode> winner = pool.submit(this::performGenerateReport);

            // 第一个请求已通过 claim 并阻塞在 AI 内（30s 有界等待）
            assertTrue(aiEntered.await(30, TimeUnit.SECONDS), "第一个请求应在30s内进入AI调用");

            // 中程断言：生成权 CAS 已真实提交（本类无测试事务，读到的即已提交数据）
            InterviewSession mid = interviewSessionMapper.selectById(sessionId);
            assertEquals(1, mid.getReportStatus(), "第一个请求应已把报告状态置为生成中");
            assertNull(mid.getReportErrorMessage());

            // 第二个请求同步执行：返回真实的当前状态（生成中），且不触发模型调用
            JsonNode loser = performGenerateReport();
            assertEquals(200, loser.get("code").asInt(), "输家应正常返回当前状态");
            assertEquals(1, loser.get("data").get("reportStatus").asInt(), "输家应收到生成中状态");
            assertEquals(0, fakeChatModel.getCallCount(), "输家不得触发模型调用（辅助证据）");

            // 放行第一个请求 → 后台任务正常完成生成
            releaseAi.countDown();
            JsonNode first = winner.get(60, TimeUnit.SECONDS);
            assertEquals(200, first.get("code").asInt(), "赢家应正常认领生成任务");
            assertEquals(1, first.get("data").get("reportStatus").asInt(), "赢家返回认领时的生成中状态");

            // 后台任务完成后：恰一份报告、三条评分、会话总分与报告一致、
            // 报告状态 2、错误摘要清空、EVALUATION 调用日志恰一条
            AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 2, 30_000);
            assertEquals(1, sessionSummaryMapper.selectCount(
                    new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, sessionId)));
            assertEquals(3, answerScoreMapper.selectCount(
                    new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getSessionId, sessionId)));
            InterviewSession done = interviewSessionMapper.selectById(sessionId);
            assertEquals(2, done.getReportStatus());
            assertNull(done.getReportErrorMessage());
            JsonNode report = jsonMapper.readTree(mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                    .andReturn().getResponse().getContentAsString());
            BigDecimal reportTotal = report.get("data").get("totalScore").decimalValue();
            assertEquals(0, reportTotal.compareTo(done.getScore()), "会话总分必须与报告总分一致");
            assertEquals(1, aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLog>()
                    .eq(AiCallLog::getUserId, testUserId)
                    .eq(AiCallLog::getScene, "EVALUATION")), "EVALUATION 调用日志应恰有一条");
        } finally {
            // 无条件释放闸门并关闭线程池：任何断言失败都不会让后台线程挂死
            releaseAi.countDown();
            pool.shutdownNow();
        }
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    private JsonNode performGenerateReport() {
        try {
            String response = mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                    .andReturn().getResponse().getContentAsString();
            return jsonMapper.readTree(response);
        } catch (Exception e) {
            throw new IllegalStateException("generate report 请求失败", e);
        }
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

}
