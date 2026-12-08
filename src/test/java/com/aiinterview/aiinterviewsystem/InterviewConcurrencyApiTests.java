package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.PracticeQuestion;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.entity.User;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.PracticeQuestionMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.aiinterview.aiinterviewsystem.support.AiTestConfig;
import com.aiinterview.aiinterviewsystem.support.AwaitTestSupport;
import com.aiinterview.aiinterviewsystem.support.FakeChatModel;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 面试流程并发一致性测试（阶段 7·任务三）：
 * 验证状态 CAS 抢占保证"并发请求只有一个能赢得状态迁移"，
 * 消息序列不被并发写坏，报告生成链路保持可用。
 *
 * 注意：本类刻意不继承 @Transactional 基类——
 * 事务测试包装下，测试线程插入的数据对 HTTP 请求线程（不同连接）不可见，
 * 并发测试必须在真实提交的数据上运行。
 * 每条测试自建独立的用户/JD/简历/会话数据，@AfterEach 按 id 精确清理，不触碰既有数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
class InterviewConcurrencyApiTests {

    private static final String JD_ANALYSIS_JSON = """
            {
              "position": "Java后端开发工程师",
              "positionLevel": "中级",
              "skills": [
                {"name": "Java", "importance": "高"},
                {"name": "MySQL", "importance": "中"},
                {"name": "Redis", "importance": "低"}
              ],
              "requirements": ["3年以上Java开发经验", "熟悉分布式系统"],
              "testDirections": ["Java并发原理", "MySQL索引优化"]
            }
            """;

    private static final String RESUME_ANALYSIS_JSON = """
            {
              "summary": "5年后端开发经验的Java工程师",
              "skills": ["Java", "MySQL"],
              "experiences": [{"company": "某公司", "position": "后端工程师", "duration": "2021-2025", "description": "订单系统开发"}],
              "projects": [{"name": "订单系统重构", "description": "重构核心订单链路", "responsibilities": ["设计分库分表方案"], "techStack": ["Java", "MySQL"], "highlights": ["QPS提升3倍"]}],
              "evidence": [{"skill": "Java", "detail": "主导订单系统重构"}]
            }
            """;

    private static final String QUESTION_JAVA_L3 = """
            {"currentSkill":"Java","capabilityLevel":"L3","question":"请介绍你项目中的Java并发实践","questionType":"PROJECT","reason":"从简历项目切入"}
            """;

    private static final String QUESTION_JAVA_L4 = """
            {"currentSkill":"Java","capabilityLevel":"L4","question":"线上接口响应变慢，如何排查和优化？","questionType":"SCENARIO","reason":"追问并发实践场景"}
            """;

    /** 第三轮题目：与第二轮题面不同（重复题面会被第二组重复门禁 R3 拦截）。 */
    private static final String QUESTION_JAVA_L5 = """
            {"currentSkill":"Java","capabilityLevel":"L4","question":"如果要把并发任务的失败率压到千分之一，你会怎么设计重试与补偿？","questionType":"DEPTH","reason":"追问可靠性设计"}
            """;

    private static final String ANALYSIS_FOLLOW_UP = """
            {"currentSkill":"Java","capabilityLevel":"L2","answerSummary":"回答停留在概念层面","evidence":[],"evidenceSufficiency":"INSUFFICIENT","strengths":[],"gaps":["缺少项目细节"],"suggestedNextAction":"FOLLOW_UP","followUpDirection":"追问其项目中并发问题的实际处理","nextSkill":null,"nextLevel":null}
            """;

    /**
     * 第二次追问：<b>追问方向必须与上一次不同</b>。
     * 第二组追问治理的方向去重（R4）会把重复方向判为不可追问并强制切换技能，
     * 夹具若复用同一段方向文字，本用例断言的 FOLLOW_UP 就不再成立。
     */
    private static final String ANALYSIS_FOLLOW_UP_DEEPER = """
            {"currentSkill":"Java","capabilityLevel":"L2","answerSummary":"仍停留在概念层面","evidence":[],"evidenceSufficiency":"INSUFFICIENT","strengths":[],"gaps":["缺少线上定位细节"],"suggestedNextAction":"FOLLOW_UP","followUpDirection":"追问线上故障的定位顺序与判断依据","nextSkill":null,"nextLevel":null}
            """;

    private static final String ANALYSIS_END = """
            {"currentSkill":"Java","capabilityLevel":"L3","answerSummary":"回答正确且完整","evidence":["结合项目细节说明"],"evidenceSufficiency":"SUFFICIENT","strengths":["基础扎实"],"gaps":[],"suggestedNextAction":"END","followUpDirection":null,"nextSkill":null,"nextLevel":null}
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
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private PracticeQuestionMapper practiceQuestionMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private User testUser;

    private JobDescription testJd;

    private JobDescriptionVersion testJdVersion;

    private JobDescriptionAnalysis testJdAnalysis;

    private Resume testResume;

    private ResumeAnalysis testResumeAnalysis;

    private Long sessionId;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        // 注册并登录本测试专属用户：会话流请求以其 token 执行，归属一致
        String username = "concurrency_test_" + System.nanoTime();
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
        testUser = userMapper.selectById(loginData.get("userId").asLong());

        LocalDateTime now = LocalDateTime.now();

        testJd = new JobDescription();
        testJd.setUserId(testUser.getId());
        testJd.setCreateTime(now);
        testJd.setUpdateTime(now);
        jobDescriptionMapper.insert(testJd);

        testJdVersion = new JobDescriptionVersion();
        testJdVersion.setJobDescriptionId(testJd.getId());
        testJdVersion.setVersion(1);
        testJdVersion.setTitle("Java后端开发工程师");
        testJdVersion.setContent("JD原文");
        testJdVersion.setStatus(2);
        testJdVersion.setCreateTime(now);
        testJdVersion.setUpdateTime(now);
        jobDescriptionVersionMapper.insert(testJdVersion);

        testJdAnalysis = new JobDescriptionAnalysis();
        testJdAnalysis.setJobDescriptionVersionId(testJdVersion.getId());
        testJdAnalysis.setStatus(1);
        testJdAnalysis.setAnalysisResult(JD_ANALYSIS_JSON);
        testJdAnalysis.setModelName("test-model");
        testJdAnalysis.setCreateTime(now);
        testJdAnalysis.setUpdateTime(now);
        jobDescriptionAnalysisMapper.insert(testJdAnalysis);

        testResume = new Resume();
        testResume.setUserId(testUser.getId());
        testResume.setContent("张三的简历原文");
        testResume.setCreateTime(now);
        testResume.setUpdateTime(now);
        resumeMapper.insert(testResume);

        testResumeAnalysis = new ResumeAnalysis();
        testResumeAnalysis.setResumeId(testResume.getId());
        testResumeAnalysis.setStatus(1);
        testResumeAnalysis.setAnalysisResult(RESUME_ANALYSIS_JSON);
        testResumeAnalysis.setModelName("test-model");
        testResumeAnalysis.setCreateTime(now);
        testResumeAnalysis.setUpdateTime(now);
        resumeAnalysisMapper.insert(testResumeAnalysis);

        InterviewSession session = new InterviewSession();
        session.setUserId(testUser.getId());
        session.setJobDescriptionVersionId(testJdVersion.getId());
        session.setResumeId(testResume.getId());
        session.setStatus("INIT");
        session.setCreateTime(now);
        session.setUpdateTime(now);
        interviewSessionMapper.insert(session);
        sessionId = session.getId();
    }

    /**
     * 只清理本测试创建的 id 关联数据，绝不触碰既有数据。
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
        if (testUser != null) {
            // AI 调用日志由 REQUIRES_NEW 独立提交，统一经测试清理组件在独立事务中删除
            aiCallLogTestCleaner.deleteForUser(testUser.getId());
            weakPointMapper.delete(new LambdaQueryWrapper<WeakPoint>()
                    .eq(WeakPoint::getUserId, testUser.getId()));
            practiceQuestionMapper.delete(new LambdaQueryWrapper<PracticeQuestion>()
                    .eq(PracticeQuestion::getUserId, testUser.getId()));
        }
        if (testJdAnalysis != null) {
            jobDescriptionAnalysisMapper.deleteById(testJdAnalysis.getId());
        }
        if (testJdVersion != null) {
            jobDescriptionVersionMapper.deleteById(testJdVersion.getId());
        }
        if (testJd != null) {
            jobDescriptionMapper.deleteById(testJd.getId());
        }
        if (testResumeAnalysis != null) {
            resumeAnalysisMapper.deleteById(testResumeAnalysis.getId());
        }
        if (testResume != null) {
            resumeMapper.deleteById(testResume.getId());
        }
        if (testUser != null) {
            userMapper.deleteById(testUser.getId());
        }
    }

    // ==================== CAS 语义（确定性） ====================

    @Test
    void updateStatusIfCurrent_winsOnceThenRejected_endIsAbsorbing() {
        LocalDateTime now = LocalDateTime.now();

        // 第一次 CAS 抢占成功（1 行），第二次相同条件 CAS 失败（0 行）—— 无并发依赖，纯数据库语义
        int first = interviewSessionMapper.updateStatusIfCurrent(
                sessionId, "INIT", "WAIT_ANSWER", "Java", now, null);
        assertEquals(1, first);
        int second = interviewSessionMapper.updateStatusIfCurrent(
                sessionId, "INIT", "WAIT_ANSWER", "Java", now, null);
        assertEquals(0, second);

        // 字段语义：currentSkill 已写入，endTime 仍为空（非终态）
        InterviewSession afterStart = interviewSessionMapper.selectById(sessionId);
        assertEquals("WAIT_ANSWER", afterStart.getStatus());
        assertEquals("Java", afterStart.getCurrentSkill());
        assertNull(afterStart.getEndTime());

        // 非空才更新：FOLLOW_UP 迁移传空 currentSkill/endTime → 两者保持不变
        int followUp = interviewSessionMapper.updateStatusIfCurrent(
                sessionId, "WAIT_ANSWER", "FOLLOW_UP", null, now, null);
        assertEquals(1, followUp);
        InterviewSession afterFollowUp = interviewSessionMapper.selectById(sessionId);
        assertEquals("FOLLOW_UP", afterFollowUp.getStatus());
        assertEquals("Java", afterFollowUp.getCurrentSkill());
        assertNull(afterFollowUp.getEndTime());

        // END 是吸收态：第一次结束成功，第二次返回 0 行
        int endFirst = interviewSessionMapper.endIfNotEnded(sessionId, now);
        assertEquals(1, endFirst);
        int endSecond = interviewSessionMapper.endIfNotEnded(sessionId, now);
        assertEquals(0, endSecond);

        InterviewSession afterEnd = interviewSessionMapper.selectById(sessionId);
        assertEquals("END", afterEnd.getStatus());
        assertNotNull(afterEnd.getEndTime());
        // 结束不覆盖当前技能
        assertEquals("Java", afterEnd.getCurrentSkill());
    }

    // ==================== 并发 API 测试 ====================

    @Test
    void concurrentSubmitAnswer_oneSucceeds_oneRejected_thenReportGenerable() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        startSession();

        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        List<JsonNode> results = runConcurrently(
                () -> submitAnswer("并发回答A"),
                () -> submitAnswer("并发回答B"));

        // 不变式：恰好一个成功、一个被拒绝（拒绝可能是 CAS 失败或状态检查失败，两者都合法）
        assertEquals(1, results.stream().filter(r -> r.get("code").asInt() == 200).count());
        assertEquals(1, results.stream().filter(r -> r.get("code").asInt() == 400).count());

        // 只产生一组回答+分析：消息序列 Q → A → AN，未被并发写坏
        List<InterviewMessage> messages = messagesOf(sessionId);
        assertEquals(3, messages.size());
        assertEquals("QUESTION", messages.get(0).getMessageType());
        assertEquals("ANSWER", messages.get(1).getMessageType());
        assertEquals("ANALYSIS", messages.get(2).getMessageType());

        // 会话进入 FOLLOW_UP，可正常续面：出题 → 回答 → END
        JsonNode sessionNow = jsonMapper.readTree(mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andReturn().getResponse().getContentAsString());
        assertEquals("FOLLOW_UP", sessionNow.get("data").get("status").asText());

        fakeChatModel.respondWith(QUESTION_JAVA_L4);
        nextQuestion();
        // 第二次追问必须换方向：重复方向会被第二组治理判为不可追问并切换技能
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP_DEEPER);
        JsonNode secondSubmit = submitAnswer("第二轮回答");
        assertEquals(200, secondSubmit.get("code").asInt());
        assertEquals("FOLLOW_UP", secondSubmit.get("data").get("status").asText());

        // 第三轮：有效回答达到 3 次且 JD 中 high 技能（Java）已覆盖 → 满足正常结束条件，
        // AI 的 END 建议此时才被接受（新规则：最少 3 次有效回答 + high 技能全部覆盖）
        fakeChatModel.respondWith(QUESTION_JAVA_L5);
        nextQuestion();
        fakeChatModel.respondWith(ANALYSIS_END);
        JsonNode finalSubmit = submitAnswer("最终回答");
        assertEquals(200, finalSubmit.get("code").asInt());
        assertEquals("END", finalSubmit.get("data").get("status").asText());

        // 报告仍可正常生成（3 轮、消息序列完整）：异步认领后等待后台任务完成
        List<Long> analysisIds = analysisMessageIds();
        assertEquals(3, analysisIds.size());
        fakeChatModel.respondWith(evaluationResponse(analysisIds));
        JsonNode report = jsonMapper.readTree(mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andReturn().getResponse().getContentAsString());
        assertEquals(200, report.get("code").asInt());
        assertEquals(1, report.get("data").get("reportStatus").asInt());
        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 2, 15_000);
        JsonNode done = jsonMapper.readTree(mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andReturn().getResponse().getContentAsString());
        assertEquals(0, new BigDecimal("6.00").compareTo(done.get("data").get("totalScore").decimalValue()));
        // 三轮均可评分：evidenceRefs 3 条，session.score 已回填
        assertEquals(3, done.get("data").get("evidenceRefs").size());
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertEquals(0, new BigDecimal("6.00").compareTo(session.getScore()));
    }

    @Test
    void concurrentNextQuestion_atMostOneQuestion() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        startSession();
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        submitAnswer("回答");
        // FOLLOW_UP，消息 = Q,A,AN

        fakeChatModel.respondWith(QUESTION_JAVA_L4);
        List<JsonNode> results = runConcurrently(
                this::nextQuestion,
                this::nextQuestion);

        assertEquals(1, results.stream().filter(r -> r.get("code").asInt() == 200).count());
        assertEquals(1, results.stream().filter(r -> r.get("code").asInt() == 400).count());

        // 最多一个新问题：消息总数 4，且最后一个必须是 QUESTION
        List<InterviewMessage> messages = messagesOf(sessionId);
        assertEquals(4, messages.size());
        assertEquals("QUESTION", messages.get(3).getMessageType());
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertEquals("WAIT_ANSWER", session.getStatus());
    }

    @Test
    void concurrentStart_atMostOneQuestion() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        List<JsonNode> results = runConcurrently(
                this::startSession,
                this::startSession);

        assertEquals(1, results.stream().filter(r -> r.get("code").asInt() == 200).count());
        assertEquals(1, results.stream().filter(r -> r.get("code").asInt() == 400).count());

        List<InterviewMessage> messages = messagesOf(sessionId);
        assertEquals(1, messages.size());
        assertEquals("QUESTION", messages.get(0).getMessageType());
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertEquals("WAIT_ANSWER", session.getStatus());
        assertEquals("Java", session.getCurrentSkill());
    }

    @Test
    void concurrentSubmitAnswerAndEnd_finalStateEnd_noResurrection() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        startSession();

        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        List<JsonNode> results = runConcurrently(
                () -> submitAnswer("与结束竞争的答案"),
                this::endSession);

        // end 的 CAS 接受任何非终态 → 必然成功；提交回答胜则 200、败则 400
        assertEquals(200, results.get(1).get("code").asInt());

        // 核心不变式：无论谁先提交，最终状态必须是 END（提交绝不允许把 END 复活回 FOLLOW_UP）
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertEquals("END", session.getStatus());
        assertNotNull(session.getEndTime());

        // 消息序列合法：end 先赢 → 只有 Q；提交先赢 → Q,A,AN
        List<InterviewMessage> messages = messagesOf(sessionId);
        assertTrue(messages.size() == 1 || messages.size() == 3,
                "消息数应为 1 或 3，实际 " + messages.size());
        if (messages.size() == 3) {
            assertEquals("QUESTION", messages.get(0).getMessageType());
            assertEquals("ANSWER", messages.get(1).getMessageType());
            assertEquals("ANALYSIS", messages.get(2).getMessageType());
        }
    }

    @Test
    void concurrentNextQuestionAndEnd_noQuestionAfterEnd() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        startSession();
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        submitAnswer("回答");
        // FOLLOW_UP，消息 = Q,A,AN

        fakeChatModel.respondWith(QUESTION_JAVA_L4);
        List<JsonNode> results = runConcurrently(
                this::nextQuestion,
                this::endSession);

        // 核心不变式：最终状态必须是 END；若下一题败于 CAS，END 之后不得再插入新问题
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertEquals("END", session.getStatus());
        assertNotNull(session.getEndTime());

        List<InterviewMessage> messages = messagesOf(sessionId);
        assertTrue(messages.size() == 3 || messages.size() == 4,
                "消息数应为 3 或 4，实际 " + messages.size());
        if (messages.size() == 4) {
            // 下一题先赢的场景：问题在 END 之前提交，序列合法且终态仍为 END
            assertEquals("QUESTION", messages.get(3).getMessageType());
            assertEquals(200, results.get(0).get("code").asInt());
        } else {
            assertEquals(400, results.get(0).get("code").asInt());
        }
        // end 的 CAS 接受任何非终态 → 必然成功
        assertEquals(200, results.get(1).get("code").asInt());
    }

    @Test
    void submitAnswer_abaDetected_rollsBackWithoutCorruptingMessages() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        startSession();
        // 初始状态：WAIT_ANSWER，消息 Q1

        // 线程 A：旧提交请求 —— 用一次性阻塞钩子把它停在 AI 分析调用中
        // （事务外、无锁、零写入，是唯一可在不修改业务代码的前提下插入同步点的位置）
        CountDownLatch analysisEntered = new CountDownLatch(1);
        CountDownLatch releaseAnalysis = new CountDownLatch(1);
        fakeChatModel.blockNextCall(analysisEntered, releaseAnalysis);
        Future<JsonNode> oldSubmit = submitInBackground(() -> submitAnswer("旧请求的回答"));
        assertTrue(analysisEntered.await(30, TimeUnit.SECONDS), "旧提交应已进入 AI 分析");

        // 线程 B（测试线程）：新提交正常完成 —— WAIT_ANSWER → FOLLOW_UP，写入 A+AN（Q1 已被回答）
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        JsonNode newSubmit = submitAnswer("新请求的回答");
        assertEquals(200, newSubmit.get("code").asInt());
        assertEquals("FOLLOW_UP", newSubmit.get("data").get("status").asText());

        // 线程 C（测试线程）：下一题 —— 插入 Q2，状态回到 WAIT_ANSWER（构成 ABA）
        fakeChatModel.respondWith(QUESTION_JAVA_L4);
        JsonNode next = nextQuestion();
        assertEquals(200, next.get("code").asInt());
        assertEquals("WAIT_ANSWER", interviewSessionMapper.selectById(sessionId).getStatus());

        // 放行旧提交：其 CAS(from=WAIT_ANSWER) 将成功（状态值恰好回到 WAIT_ANSWER），
        // 随后 latestQuestion 复核发现最新问题已不是它分析的 Q1 → 必须拒绝并整体回滚
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        releaseAnalysis.countDown();
        JsonNode old = oldSubmit.get(60, TimeUnit.SECONDS);

        // 1. 旧提交被拒绝，且命中 ABA 复核分支的业务文案（不是前置状态检查的文案）
        assertEquals(400, old.get("code").asInt());
        assertTrue(old.get("message").asText().contains("状态已变化"),
                "应命中 ABA 复核分支的拒绝信息，实际：" + old.get("message").asText());

        // 2. 消息完整性：只有 Q1,A,AN,Q2 —— 旧请求的 ANSWER/ANALYSIS 已被回滚，无重复、无半写入
        List<InterviewMessage> messages = messagesOf(sessionId);
        assertEquals(4, messages.size());
        assertEquals("QUESTION", messages.get(0).getMessageType());
        assertEquals("ANSWER", messages.get(1).getMessageType());
        assertEquals("ANALYSIS", messages.get(2).getMessageType());
        assertEquals("QUESTION", messages.get(3).getMessageType());

        // 3. 状态正确：等待 Q2 的回答（ABA 分支把已成功的 CAS 一并回滚）
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        assertEquals("WAIT_ANSWER", session.getStatus());
        assertNull(session.getEndTime());

        // 4. 报告链路不受污染：继续回答 Q2 → 追问 → 第三轮 END → 报告成功生成
        // 第二次追问换方向：重复方向会被第二组治理判为不可追问并切换技能
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP_DEEPER);
        JsonNode second = submitAnswer("回答Q2");
        assertEquals(200, second.get("code").asInt());
        assertEquals("FOLLOW_UP", second.get("data").get("status").asText());
        fakeChatModel.respondWith(QUESTION_JAVA_L5);
        nextQuestion();
        fakeChatModel.respondWith(ANALYSIS_END);
        JsonNode third = submitAnswer("回答Q3");
        assertEquals(200, third.get("code").asInt());
        assertEquals("END", third.get("data").get("status").asText());

        List<Long> analysisIds = analysisMessageIds();
        assertEquals(3, analysisIds.size());
        fakeChatModel.respondWith(evaluationResponse(analysisIds));
        JsonNode report = jsonMapper.readTree(mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andReturn().getResponse().getContentAsString());
        assertEquals(200, report.get("code").asInt());
        AwaitTestSupport.awaitReportStatus(interviewSessionMapper, sessionId, 2, 15_000);
        JsonNode done = jsonMapper.readTree(mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andReturn().getResponse().getContentAsString());
        assertEquals(3, done.get("data").get("evidenceRefs").size());
    }

    // ==================== 辅助 ====================

    /**
     * 在独立线程中执行一个请求任务（单线程池，提交后立即 shutdown 不影响任务运行）。
     * 与 runConcurrently 的区别：返回 Future 而不等待完成，供调用方在受控时机 join。
     */
    private Future<JsonNode> submitInBackground(Callable<JsonNode> task) {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            return pool.submit(task);
        } finally {
            pool.shutdown();
        }
    }

    /**
     * 用 CountDownLatch 对齐并发请求的启动时刻，不依赖 sleep / 调度偶然性。
     * 各请求内部由数据库行锁决定胜负，两个方向的交错结果都满足测试断言的不变式。
     */
    @SafeVarargs
    private final List<JsonNode> runConcurrently(Callable<JsonNode>... tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.length);
        try {
            CountDownLatch ready = new CountDownLatch(1);
            CountDownLatch threadsStarted = new CountDownLatch(tasks.length);
            List<Future<JsonNode>> futures = new ArrayList<>();
            for (Callable<JsonNode> task : tasks) {
                futures.add(pool.submit(() -> {
                    threadsStarted.countDown();
                    ready.await();
                    return task.call();
                }));
            }
            threadsStarted.await();
            ready.countDown();
            List<JsonNode> results = new ArrayList<>();
            for (Future<JsonNode> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    private JsonNode startSession() throws Exception {
        String response = mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response);
    }

    private JsonNode submitAnswer(String content) throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of("content", content));
        String response = mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response);
    }

    private JsonNode nextQuestion() throws Exception {
        String response = mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response);
    }

    private JsonNode endSession() throws Exception {
        String response = mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/end")))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response);
    }

    private List<InterviewMessage> messagesOf(Long id) {
        return interviewMessageMapper.selectList(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, id)
                        .orderByAsc(InterviewMessage::getId));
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
     * 组装合法综合评分响应：每题 8.0（不低于 6，避免误建薄弱点），
     * 五维度各 6.0 → 加权总分 6.0。
     */
    private String evaluationResponse(List<Long> messageIds) throws Exception {
        List<Map<String, Object>> answerScores = new ArrayList<>();
        for (Long id : messageIds) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", id);
            item.put("score", new BigDecimal("8.0"));
            item.put("confidence", new BigDecimal("0.9"));
            item.put("reasoning", "根据回答中的证据评分");
            item.put("strengths", List.of("表达清晰"));
            item.put("weaknesses", List.of());
            item.put("evidence", List.of("回答证据点"));
            answerScores.add(item);
        }
        String[] dimKeys = {"technicalDepth", "problemSolving", "projectAuthenticity", "communication", "jdFit"};
        Map<String, Object> dims = new LinkedHashMap<>();
        for (String key : dimKeys) {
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
