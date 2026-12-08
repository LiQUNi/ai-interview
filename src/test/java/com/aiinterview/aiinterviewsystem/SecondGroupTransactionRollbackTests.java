package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpGovernor;
import com.aiinterview.aiinterviewsystem.service.interview.followup.QuestionHistory;
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.aiinterview.aiinterviewsystem.support.AiTestConfig;
import com.aiinterview.aiinterviewsystem.support.FakeChatModel;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第二组 T6：{@code nextQuestion} 的<b>真实事务回滚</b>验证（补充验收缺口）。
 *
 * <p>为什么单独建类：{@link com.aiinterview.aiinterviewsystem.support.BaseFlowTest} 带类级
 * {@code @Transactional}，业务代码里的 {@code TransactionTemplate} 会加入测试事务，
 * 失败只会标记外层事务回滚，<b>观察不到</b>真实的提交/回滚边界，因此本类
 * <b>不使用测试级事务</b>（参考 {@code AiCallLogPersistenceTests} 的组织方式）。
 *
 * <p>故障注入点选择：{@code nextQuestion} 的写事务顺序是
 * "CAS 抢占状态 → 插入 QUESTION 消息"，两者在同一事务内。
 * 这里让 <b>QUESTION 插入</b>抛出异常，而不是让 CAS 失败：
 * <ul>
 *   <li>CAS 失败时事务内没有产生任何写入，回滚不可观测；</li>
 *   <li>CAS 成功后再让插入失败，则"状态已被改为 WAIT_ANSWER"这一真实写入必须被回滚，
 *       才能证明 Spring 事务真实生效。</li>
 * </ul>
 * 注入方式为测试上下文中的 {@code @Primary} Mapper 代理（仅对
 * {@code messageType=QUESTION} 的 insert 抛异常），异常由真实业务事务内部抛出，
 * 回滚由 Spring 的真实事务管理器执行——未 Mock 事务管理器，未手工删除数据。
 *
 * <p>数据隔离：每个测试注册独立用户，{@code @AfterEach} 按该用户 / 会话删除本测试产生的全部数据
 * （本类无测试事务，不清理会留下真实数据）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({AiTestConfig.class, SecondGroupTransactionRollbackTests.FailingQuestionInsertConfig.class})
@TestPropertySource(properties = {
        "spring.ai.deepseek.api-key=test-key",
        // 与其它面试流测试保持一致：报告同步生成，避免异步线程干扰
        "ai.report.async=false"})
class SecondGroupTransactionRollbackTests {

    /** 首题（含目标技能名，满足正文一致性校验） */
    private static final String QUESTION_JAVA_L3 = """
            {"currentSkill":"Java","capabilityLevel":"L3","question":"请介绍你项目中的Java并发实践","questionType":"PROJECT","reason":"从简历项目切入"}
            """;

    /** 第一轮分析：允许追问，并给出一个追问方向（该方向只有在 QUESTION 真正落库后才应被消耗） */
    private static final String ANALYSIS_FOLLOW_UP = """
            {"currentSkill":"Java","capabilityLevel":"L2","answerSummary":"回答停留在概念层面","evidence":[],"evidenceSufficiency":"INSUFFICIENT","strengths":[],"gaps":["缺少项目细节"],"suggestedNextAction":"FOLLOW_UP","followUpDirection":"追问其项目中并发问题的实际处理","nextSkill":null,"nextLevel":null}
            """;

    /** 本次"即将落库但插入失败"的题目：正文唯一，便于断言没有残留 */
    private static final String FAILED_QUESTION_TEXT = "请说明 Java 线程池在事务回滚测试中的容量估算方式";

    private static final String FAILED_QUESTION_JSON = """
            {"currentSkill":"Java","capabilityLevel":"L4","question":"%s","questionType":"DEPTH","reason":"事务回滚测试"}
            """.formatted(FAILED_QUESTION_TEXT);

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
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    @Autowired
    private FollowUpGovernor followUpGovernor;

    @Autowired
    private QuestionInsertFault questionInsertFault;

    private Long testUserId;

    private Long jdId;

    private Long jdVersionId;

    private Long resumeId;

    private String testUserToken;

    /** 本测试创建的会话，用于精确清理 */
    private final List<Long> createdSessionIds = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        questionInsertFault.disable();
        createdSessionIds.clear();

        String username = "t6_rollback_" + System.nanoTime();
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", username, "password", "123456"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        MvcResult login = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", username, "password", "123456"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode loginData = jsonMapper.readTree(login.getResponse().getContentAsString()).get("data");
        testUserToken = loginData.get("token").asText();
        testUserId = loginData.get("userId").asLong();

        LocalDateTime now = LocalDateTime.now();
        JobDescription jd = new JobDescription();
        jd.setUserId(testUserId);
        jd.setCreateTime(now);
        jd.setUpdateTime(now);
        jobDescriptionMapper.insert(jd);
        jdId = jd.getId();

        JobDescriptionVersion version = new JobDescriptionVersion();
        version.setJobDescriptionId(jdId);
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
    }

    @AfterEach
    void cleanup() {
        // 本类没有测试事务：所有数据都是真实提交的，必须显式清理，且只清本测试创建的行
        questionInsertFault.disable();
        for (Long sessionId : createdSessionIds) {
            interviewMessageMapper.delete(new LambdaQueryWrapper<InterviewMessage>()
                    .eq(InterviewMessage::getSessionId, sessionId));
            interviewSessionMapper.deleteById(sessionId);
        }
        if (jdVersionId != null) {
            jobDescriptionAnalysisMapper.delete(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                    .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, jdVersionId));
            jobDescriptionVersionMapper.deleteById(jdVersionId);
        }
        if (jdId != null) {
            jobDescriptionMapper.deleteById(jdId);
        }
        if (resumeId != null) {
            resumeAnalysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
                    .eq(ResumeAnalysis::getResumeId, resumeId));
            resumeMapper.deleteById(resumeId);
        }
        // AI 调用日志由 REQUIRES_NEW 独立提交，须用独立事务清理
        aiCallLogTestCleaner.deleteForUser(testUserId);
        if (testUserId != null) {
            userMapper.deleteById(testUserId);
        }
    }

    // ==================== T6：nextQuestion 真实事务回滚 ====================

    @Test
    void t6_nextQuestionRollsBackCasAndQuestionInsertTogether() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3, ANALYSIS_FOLLOW_UP);

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"), "首轮之后应允许追问");

        long questionsBefore = countQuestions(sessionId);
        QuestionHistory historyBefore = historyOf(sessionId);
        InterviewSession sessionBefore = loadSession(sessionId);

        assertEquals(1, questionsBefore, "事务前只有首题");
        assertEquals("FOLLOW_UP", sessionBefore.getStatus(), "事务前状态为待出下一题");
        assertEquals(0, historyBefore.followUpCount("java"), "事务前该技能没有任何追问");
        assertTrue(historyBefore.directionsOf("java").isEmpty(), "事务前没有已用追问方向");

        // 出题在事务外完成；故障点精确落在事务内的 QUESTION 插入阶段。
        // 证据链：异常必须来自 InterviewSessionServiceImpl:442 的 insert（在 TransactionTemplate 内），
        // 而 CAS 抢占（:435）在其之前且未抛错——说明 CAS 已成功执行，其写入必须被回滚。
        fakeChatModel.respondWith(FAILED_QUESTION_JSON);
        questionInsertFault.enable();
        try {
            mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(500))
                    // 固定走 IllegalStateException 处理器，证明失败来自注入的插入异常而非其它错误
                    .andExpect(jsonPath("$.message").value("系统数据异常，请稍后重试"));
        } finally {
            questionInsertFault.disable();
        }

        // ---- 回滚后的真实数据库状态（重新查库，不用内存对象） ----
        InterviewSession sessionAfter = loadSession(sessionId);
        long questionsAfter = countQuestions(sessionId);
        QuestionHistory historyAfter = historyOf(sessionId);

        assertEquals("FOLLOW_UP", sessionAfter.getStatus(),
                "CAS 已把状态改为 WAIT_ANSWER，插入失败后必须随事务回滚恢复为 FOLLOW_UP；"
                        + "若为 WAIT_ANSWER 说明事务没有真实回滚");
        assertEquals("Java", sessionAfter.getCurrentSkill(), "当前技能不得被失败的出题改写");
        assertEquals(questionsBefore, questionsAfter, "QUESTION 数量不得增加");
        assertTrue(questionsOf(sessionId).stream()
                        .noneMatch(question -> FAILED_QUESTION_TEXT.equals(question.getContent())),
                "失败生成的题目不得残留");
        assertEquals(historyBefore.followUpCount("java"), historyAfter.followUpCount("java"),
                "累计追问次数不得因失败请求增加");
        assertEquals(historyBefore.confirmedFollowUpCount("java"), historyAfter.confirmedFollowUpCount("java"));
        assertEquals(historyBefore.unknownFollowUpCount("java"), historyAfter.unknownFollowUpCount("java"));
        assertEquals(historyBefore.directionsOf("java"), historyAfter.directionsOf("java"),
                "已用追问方向集合不得变化");

        // ---- 会话仍然可用：解除故障后重试，必须只落库一道题且只消耗一次方向 ----
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"));

        InterviewSession sessionRetried = loadSession(sessionId);
        assertEquals("WAIT_ANSWER", sessionRetried.getStatus(), "重试成功后进入等待回答");
        assertEquals(questionsBefore + 1, countQuestions(sessionId), "重试只允许落库一道题");
        QuestionHistory historyRetried = historyOf(sessionId);
        assertEquals(1, historyRetried.confirmedFollowUpCount("java"), "重试成功的追问计 1 次");
        assertEquals(List.of("追问其项目中并发问题的实际处理"), historyRetried.directionsOf("java"),
                "方向只被真正落库的追问消耗一次");
        assertEquals("FOLLOW_UP", producedBy(questionsOf(sessionId).get(1)), "重试落库的题必须是 FOLLOW_UP");
    }

    // ==================== 辅助 ====================

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + testUserToken);
    }

    private String createSession() throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "jdVersionId", jdVersionId,
                "resumeId", resumeId));
        String response = mockMvc.perform(authorized(post("/interview-sessions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        String sessionId = jsonMapper.readTree(response).get("data").get("id").asText();
        createdSessionIds.add(Long.valueOf(sessionId));
        return sessionId;
    }

    private void startSession(String sessionId) throws Exception {
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"));
    }

    private String submitAnswer(String sessionId, String answer) throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of("content", answer));
        String response = mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("data").get("status").asText();
    }

    private InterviewSession loadSession(String sessionId) {
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertNotNull(session, "会话必须存在：" + sessionId);
        return session;
    }

    private List<InterviewMessage> questionsOf(String sessionId) {
        return interviewMessageMapper.selectList(new LambdaQueryWrapper<InterviewMessage>()
                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                .eq(InterviewMessage::getMessageType, "QUESTION")
                .orderByAsc(InterviewMessage::getId));
    }

    private long countQuestions(String sessionId) {
        return interviewMessageMapper.selectCount(new LambdaQueryWrapper<InterviewMessage>()
                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                .eq(InterviewMessage::getMessageType, "QUESTION"));
    }

    private QuestionHistory historyOf(String sessionId) {
        List<InterviewMessage> messages = interviewMessageMapper.selectList(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .orderByAsc(InterviewMessage::getId));
        return followUpGovernor.historyOf(messages);
    }

    private String producedBy(InterviewMessage question) {
        try {
            return jsonMapper.readTree(question.getStructuredData()).path("producedBy").asText("");
        } catch (Exception e) {
            return "";
        }
    }

    // ==================== 故障注入（仅测试上下文） ====================

    /**
     * QUESTION 插入故障开关：只影响本测试上下文中的 {@code InterviewMessageMapper}。
     */
    static class QuestionInsertFault {

        private final AtomicBoolean enabled = new AtomicBoolean(false);

        void enable() {
            enabled.set(true);
        }

        void disable() {
            enabled.set(false);
        }

        boolean isEnabled() {
            return enabled.get();
        }
    }

    /**
     * 测试专用 Mapper 替换：{@code @Primary} 的 JDK 动态代理，委托真实 Mapper，
     * 仅在开关打开且插入的是 QUESTION 消息时抛出异常。
     *
     * <p>异常由业务事务内部抛出（CAS 之后、提交之前），因此触发的是 Spring 的真实回滚，
     * 而不是测试侧手工删除数据或 Mock 事务管理器。
     */
    @TestConfiguration
    static class FailingQuestionInsertConfig {

        @Bean
        QuestionInsertFault questionInsertFault() {
            return new QuestionInsertFault();
        }

        @Bean
        @Primary
        InterviewMessageMapper failingQuestionInsertInterviewMessageMapper(
                @Qualifier("interviewMessageMapper") InterviewMessageMapper delegate,
                QuestionInsertFault fault) {
            return (InterviewMessageMapper) Proxy.newProxyInstance(
                    InterviewMessageMapper.class.getClassLoader(),
                    new Class<?>[]{InterviewMessageMapper.class},
                    new FaultInjectingHandler(delegate, fault));
        }
    }

    /**
     * 委托 + 定点抛异常。
     */
    private static final class FaultInjectingHandler implements InvocationHandler {

        private final InterviewMessageMapper delegate;

        private final QuestionInsertFault fault;

        private FaultInjectingHandler(InterviewMessageMapper delegate, QuestionInsertFault fault) {
            this.delegate = delegate;
            this.fault = fault;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (fault.isEnabled()
                    && "insert".equals(method.getName())
                    && args != null
                    && args.length == 1
                    && args[0] instanceof InterviewMessage message
                    && "QUESTION".equals(message.getMessageType())) {
                throw new IllegalStateException("模拟 QUESTION 落库失败（T6 事务回滚注入）");
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getTargetException();
            }
        }
    }

}
