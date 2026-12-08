package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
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
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.aiinterview.aiinterviewsystem.support.AiTestConfig;
import com.aiinterview.aiinterviewsystem.support.AwaitTestSupport;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第四组并发与事务验收测试（审计 F11-2）：真实 MySQL 8.0.46、真实提交、独立事务连接。
 *
 * <p>验证：
 * <ul>
 *   <li>同一用户的报告写入事务由 users 行锁串行化（无丢失更新、无重复周期）；</li>
 *   <li>不同用户可以并发，互不阻塞；</li>
 *   <li>行锁在报告事务内获取并持有到提交（外部持锁时报告请求必须阻塞）；</li>
 *   <li>受影响行数不一致 → 整个报告事务回滚（无部分归属、无报告、无会话总分）；</li>
 *   <li>唯一索引作为并发兜底（两个独立连接验证）。</li>
 * </ul>
 *
 * <p>本类不使用测试事务（NOT_SUPPORTED）：并发与回滚必须在真实提交语义下观察，
 * 数据由 {@link #tearDown()} 按测试创建的 id 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({AiTestConfig.class, FourthGroupConcurrencyTests.LowScoreAiConfig.class})
@TestPropertySource(properties = {
        "spring.ai.deepseek.api-key=test-key",
        // 同步执行器：报告在请求线程内完成，两个并行请求即两个真实并发事务
        "ai.report.async=false"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class FourthGroupConcurrencyTests {

    @TestConfiguration
    static class LowScoreAiConfig {

        /**
         * 线程安全的低分评估 Provider：从评分上下文回填 messageId，统一给 5.0（低分），
         * 用于确定性构造薄弱点聚合；替代非线程安全的 FakeChatModel 脚本队列。
         */
        @Bean
        @Primary
        AiProvider lowScoreAiProvider(JsonMapper jsonMapper) {
            return new AiProvider() {

                @Override
                public AiCallResult callForJson(String systemPrompt, String userContent) {
                    try {
                        JsonNode context = jsonMapper.readTree(userContent);
                        JsonNode answers = context.path("answers");
                        if (!answers.isArray() || answers.isEmpty()) {
                            throw new AiServiceException(AiErrorType.UNEXPECTED,
                                    "并发测试 Provider 仅支持综合评分场景");
                        }
                        ObjectNode root = jsonMapper.createObjectNode();
                        ArrayNode scores = root.putArray("answerScores");
                        for (JsonNode answer : answers) {
                            ObjectNode item = scores.addObject();
                            item.put("messageId", answer.path("messageId").asLong());
                            item.put("score", new BigDecimal("5.0"));
                            item.put("confidence", new BigDecimal("0.9"));
                            item.put("reasoning", "并发测试固定低分");
                            item.putArray("strengths");
                            item.putArray("weaknesses").add("细节不足");
                            item.putArray("evidence").add("回答证据点");
                        }
                        ObjectNode dimensions = root.putObject("dimensionScores");
                        for (String key : List.of("technicalDepth", "problemSolving", "projectAuthenticity",
                                "communication", "jdFit")) {
                            ObjectNode dimension = dimensions.putObject(key);
                            dimension.put("score", new BigDecimal("6.0"));
                            dimension.put("explanation", "并发测试维度评分");
                        }
                        root.put("projectVerifiability", "VERIFIABLE");
                        root.putArray("skillPerformance");
                        ObjectNode jdMatch = root.putObject("jdMatch");
                        jdMatch.put("score", new BigDecimal("6.0"));
                        jdMatch.put("comment", "并发测试 JD 匹配");
                        root.put("overallComment", "并发测试总体评价");
                        root.putArray("strengths").add("基础清楚");
                        root.putArray("weaknesses").add("细节不足");
                        root.putArray("suggestions").add("加强练习");
                        return AiCallResult.of(root, "concurrency-test");
                    } catch (AiServiceException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new AiServiceException(AiErrorType.UNEXPECTED, "并发测试评分响应构建失败", e);
                    }
                }

                @Override
                public String providerName() {
                    return "concurrency-test";
                }

            };
        }

    }

    private static final String JD_ANALYSIS_JSON = """
            {
              "position": "Java后端开发工程师",
              "positionLevel": "中级",
              "skills": [{"name": "Java", "importance": "高"}],
              "requirements": ["3年以上Java开发经验"],
              "testDirections": ["Java并发原理"]
            }
            """;

    private static final String RESUME_ANALYSIS_JSON = """
            {
              "summary": "5年后端开发经验的Java工程师",
              "skills": ["Java"],
              "experiences": [],
              "projects": [{"name": "订单系统重构", "description": "重构核心订单链路",
                "responsibilities": ["设计分库分表方案"], "techStack": ["Java"], "highlights": ["QPS提升3倍"]}],
              "evidence": [{"skill": "Java", "detail": "主导订单系统重构"}]
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private DataSource dataSource;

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

    @MockitoSpyBean
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private final List<Fixture> fixtures = new ArrayList<>();

    @BeforeEach
    void setUp() {
        fixtures.clear();
    }

    @AfterEach
    void tearDown() {
        for (Fixture fixture : fixtures) {
            for (Long sessionId : fixture.sessionIds()) {
                answerScoreMapper.delete(new LambdaQueryWrapper<AnswerScore>()
                        .eq(AnswerScore::getSessionId, sessionId));
                sessionSummaryMapper.delete(new LambdaQueryWrapper<SessionSummary>()
                        .eq(SessionSummary::getSessionId, sessionId));
                interviewMessageMapper.delete(new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, sessionId));
                interviewSessionMapper.deleteById(sessionId);
            }
            weakPointMapper.delete(new LambdaQueryWrapper<WeakPoint>()
                    .eq(WeakPoint::getUserId, fixture.userId()));
            resumeAnalysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
                    .eq(ResumeAnalysis::getResumeId, fixture.resumeId()));
            resumeMapper.deleteById(fixture.resumeId());
            jobDescriptionAnalysisMapper.delete(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                    .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, fixture.jdVersionId()));
            jobDescriptionVersionMapper.deleteById(fixture.jdVersionId());
            jobDescriptionMapper.deleteById(fixture.jobDescriptionId());
            aiCallLogTestCleaner.deleteForUser(fixture.userId());
            userMapper.deleteById(fixture.userId());
        }
        fixtures.clear();
    }

    // ==================== 并发用例 ====================

    @Test
    void sameUserConcurrentReportsAreSerializedByUsersLock() throws Exception {
        Fixture fixture = createFixture("conc_same_user", 2, 2);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Integer> first = pool.submit(() -> reportAfter(start, fixture, fixture.sessionIds().get(0)));
            Future<Integer> second = pool.submit(() -> reportAfter(start, fixture, fixture.sessionIds().get(1)));
            start.countDown();

            assertEquals(200, first.get(60, TimeUnit.SECONDS));
            assertEquals(200, second.get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        for (Long sessionId : fixture.sessionIds()) {
            AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 2, 20_000);
        }

        List<WeakPoint> rows = weakPoints(fixture.userId());
        assertEquals(1, rows.size(), "同一用户同一技能身份只能存在一个活跃周期（users 行锁串行化）");
        WeakPoint row = rows.get(0);
        assertEquals(4, row.getLowScoreCount(), "两个事务的低分必须全部累计，不得丢失更新");
        assertEquals(4, answerScoreMapper.selectByWeakPointId(row.getId()).size(),
                "周期统计必须与实际归属评分集合一致");
    }

    @Test
    void differentUsersConcurrentReportsBothSucceed() throws Exception {
        Fixture userA = createFixture("conc_user_a", 1, 2);
        Fixture userB = createFixture("conc_user_b", 1, 2);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Integer> first = pool.submit(() -> reportAfter(start, userA, userA.sessionIds().get(0)));
            Future<Integer> second = pool.submit(() -> reportAfter(start, userB, userB.sessionIds().get(0)));
            start.countDown();

            assertEquals(200, first.get(60, TimeUnit.SECONDS));
            assertEquals(200, second.get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, userA.sessionIds().get(0), 2, 20_000);
        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, userB.sessionIds().get(0), 2, 20_000);

        assertEquals(1, weakPoints(userA.userId()).size());
        assertEquals(1, weakPoints(userB.userId()).size());
        assertEquals(2, weakPoints(userA.userId()).get(0).getLowScoreCount());
        assertEquals(2, weakPoints(userB.userId()).get(0).getLowScoreCount());
    }

    @Test
    void usersRowLockBlocksReportUntilExternalLockReleased() throws Exception {
        Fixture fixture = createFixture("conc_lock", 1, 2);
        Long sessionId = fixture.sessionIds().get(0);

        ExecutorService pool = Executors.newFixedThreadPool(1);
        try (Connection lockConnection = dataSource.getConnection()) {
            lockConnection.setAutoCommit(false);
            try (PreparedStatement statement = lockConnection.prepareStatement(
                    "SELECT id FROM users WHERE id = ? FOR UPDATE")) {
                statement.setLong(1, fixture.userId());
                try (ResultSet ignored = statement.executeQuery()) {
                    assertTrue(ignored.next());
                }
            }

            Future<Integer> report = pool.submit(() -> report(fixture, sessionId));
            // 等待任务完成认领（report_status=1）后再观察阻塞：此时 AI 已返回、事务已进入 persistReport
            AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 1, 10_000);
            Thread.sleep(500);

            assertFalse(report.isDone(), "外部持有 users 行锁时，报告请求必须阻塞");
            assertEquals(1, interviewSessionMapper.selectById(sessionId).getReportStatus(),
                    "阻塞期间任务应停留在生成中（已认领、未落库）");

            lockConnection.rollback();
            assertEquals(200, report.get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 2, 20_000);
        assertEquals(1, weakPoints(fixture.userId()).size());
    }

    @Test
    void affectedRowsMismatchRollsBackWholeReport() throws Exception {
        Fixture fixture = createFixture("conc_rollback", 1, 2);
        Long sessionId = fixture.sessionIds().get(0);

        // 故障注入：PENDING → ASSIGNED 条件更新返回 0（模拟并发改变/状态异常）
        doReturn(0).when(answerScoreMapper).assignToWeakPoint(any(), any(), any(), any());

        assertEquals(200, report(fixture, sessionId));
        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 3, 20_000);

        assertEquals(0, answerScoreMapper.selectCount(new LambdaQueryWrapper<AnswerScore>()
                .eq(AnswerScore::getSessionId, sessionId)), "评分写入必须随事务回滚");
        assertEquals(0, sessionSummaryMapper.selectCount(new LambdaQueryWrapper<SessionSummary>()
                .eq(SessionSummary::getSessionId, sessionId)), "报告写入必须随事务回滚");
        assertEquals(0, weakPoints(fixture.userId()).size(), "不得留下部分归属的周期");
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertNull(session.getScore(), "会话总分必须随事务回滚");
        assertEquals(3, session.getReportStatus());
    }

    @Test
    void uniqueIndexIsBackstopAcrossIndependentConnections() throws Exception {
        Fixture fixture = createFixture("conc_unique", 1, 2);
        try (Connection first = dataSource.getConnection(); Connection second = dataSource.getConnection()) {
            insertActiveWeakPoint(first, fixture.userId(), "java");
            assertThrows(SQLException.class, () -> insertActiveWeakPoint(second, fixture.userId(), "java"),
                    "两个独立连接也不得为同一用户同一身份创建第二条非 CLOSED 记录");
        }
    }

    // ==================== 辅助方法 ====================

    private record Fixture(Long userId, String token, Long jobDescriptionId, Long jdVersionId,
                           Long resumeId, List<Long> sessionIds) {
    }

    private Fixture createFixture(String prefix, int sessions, int roundsPerSession) throws Exception {
        String username = prefix + "_" + System.nanoTime();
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
        Long userId = loginData.get("userId").asLong();
        String token = loginData.get("token").asText();

        LocalDateTime now = LocalDateTime.now();
        JobDescription jd = new JobDescription();
        jd.setUserId(userId);
        jd.setCreateTime(now);
        jd.setUpdateTime(now);
        jobDescriptionMapper.insert(jd);

        JobDescriptionVersion version = new JobDescriptionVersion();
        version.setJobDescriptionId(jd.getId());
        version.setVersion(1);
        version.setTitle("Java后端开发工程师");
        version.setContent("JD原文");
        version.setStatus(2);
        version.setCreateTime(now);
        version.setUpdateTime(now);
        jobDescriptionVersionMapper.insert(version);

        JobDescriptionAnalysis jdAnalysis = new JobDescriptionAnalysis();
        jdAnalysis.setJobDescriptionVersionId(version.getId());
        jdAnalysis.setStatus(1);
        jdAnalysis.setAnalysisResult(JD_ANALYSIS_JSON);
        jdAnalysis.setModelName("test-model");
        jdAnalysis.setCreateTime(now);
        jdAnalysis.setUpdateTime(now);
        jobDescriptionAnalysisMapper.insert(jdAnalysis);

        Resume resume = new Resume();
        resume.setUserId(userId);
        resume.setContent("简历原文");
        resume.setStatus(0);
        resume.setCreateTime(now);
        resume.setUpdateTime(now);
        resumeMapper.insert(resume);

        ResumeAnalysis resumeAnalysis = new ResumeAnalysis();
        resumeAnalysis.setResumeId(resume.getId());
        resumeAnalysis.setStatus(1);
        resumeAnalysis.setAnalysisResult(RESUME_ANALYSIS_JSON);
        resumeAnalysis.setModelName("test-model");
        resumeAnalysis.setCreateTime(now);
        resumeAnalysis.setUpdateTime(now);
        resumeAnalysisMapper.insert(resumeAnalysis);

        List<Long> sessionIds = new ArrayList<>();
        for (int i = 0; i < sessions; i++) {
            InterviewSession session = new InterviewSession();
            session.setUserId(userId);
            session.setJobDescriptionVersionId(version.getId());
            session.setResumeId(resume.getId());
            session.setStatus("END");
            session.setEndTime(now);
            session.setCreateTime(now);
            session.setUpdateTime(now);
            interviewSessionMapper.insert(session);
            sessionIds.add(session.getId());
            for (int round = 1; round <= roundsPerSession; round++) {
                insertRound(session.getId(), round, now.plusMinutes(round));
            }
        }

        Fixture fixture = new Fixture(userId, token, jd.getId(), version.getId(), resume.getId(), sessionIds);
        fixtures.add(fixture);
        return fixture;
    }

    private void insertRound(Long sessionId, int round, LocalDateTime time) {
        InterviewMessage question = new InterviewMessage();
        question.setSessionId(sessionId);
        question.setRole("AI");
        question.setMessageType("QUESTION");
        question.setSkill("Java");
        question.setLevel("L2");
        question.setContent("第" + round + "题：Java 并发实践");
        question.setStructuredData("{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\",\"questionType\":\"PROJECT\"}");
        question.setCreateTime(time);
        interviewMessageMapper.insert(question);

        InterviewMessage answer = new InterviewMessage();
        answer.setSessionId(sessionId);
        answer.setRole("USER");
        answer.setMessageType("ANSWER");
        answer.setContent("第" + round + "轮回答");
        answer.setCreateTime(time.plusSeconds(1));
        interviewMessageMapper.insert(answer);

        InterviewMessage analysis = new InterviewMessage();
        analysis.setSessionId(sessionId);
        analysis.setRole("AI");
        analysis.setMessageType("ANALYSIS");
        analysis.setSkill("Java");
        analysis.setLevel("L2");
        analysis.setContent("第" + round + "轮分析");
        analysis.setStructuredData("{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\","
                + "\"answerSummary\":\"摘要\",\"evidence\":[],\"evidenceSufficiency\":\"SUFFICIENT\","
                + "\"strengths\":[],\"gaps\":[],\"suggestedNextAction\":\"END\","
                + "\"followUpDirection\":null,\"nextSkill\":null,\"nextLevel\":null}");
        analysis.setCreateTime(time.plusSeconds(2));
        interviewMessageMapper.insert(analysis);
    }

    private int reportAfter(CountDownLatch start, Fixture fixture, Long sessionId) {
        try {
            start.await(10, TimeUnit.SECONDS);
            return report(fixture, sessionId);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private int report(Fixture fixture, Long sessionId) throws Exception {
        return mockMvc.perform(post("/interview-sessions/" + sessionId + "/report")
                        .header("Authorization", "Bearer " + fixture.token()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getStatus();
    }

    private List<WeakPoint> weakPoints(Long userId) {
        return weakPointMapper.selectList(new LambdaQueryWrapper<WeakPoint>()
                .eq(WeakPoint::getUserId, userId)
                .orderByAsc(WeakPoint::getId));
    }

    private void insertActiveWeakPoint(Connection connection, Long userId, String identity) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO weak_point
                    (user_id, skill, skill_identity, weakness_type, status,
                     low_score_count, high_score_count, consecutive_pass_count, create_time, update_time)
                VALUES (?, 'Java', ?, 'DEPTH', 'ACTIVE', 2, 0, 0, NOW(), NOW())
                """)) {
            statement.setLong(1, userId);
            statement.setString(2, identity);
            statement.executeUpdate();
        }
    }

}
