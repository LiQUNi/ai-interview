package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.aiinterview.aiinterviewsystem.support.AiTestConfig;
import com.aiinterview.aiinterviewsystem.support.FakeChatModel;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 面试闭环集成测试：
 * 使用 FakeChatModel 脚本化多轮面试，覆盖状态机全路径、非法操作、
 * AI 异常无脏数据、技能范围约束、消息完整性等场景。
 * 每个用例注册独立用户并以其 token 访问，归属用户完全来自认证上下文。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
@Transactional
class InterviewFlowApiTests {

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

    private static final String ANALYSIS_FOLLOW_UP = """
            {"currentSkill":"Java","capabilityLevel":"L2","answerSummary":"回答停留在概念层面","evidence":[],"evidenceSufficiency":"INSUFFICIENT","strengths":[],"gaps":["缺少项目细节"],"suggestedNextAction":"FOLLOW_UP","followUpDirection":"追问其项目中并发问题的实际处理","nextSkill":null,"nextLevel":null}
            """;

    private static final String QUESTION_JAVA_L4 = """
            {"currentSkill":"Java","capabilityLevel":"L4","question":"线上接口响应变慢，如何排查和优化？","questionType":"SCENARIO","reason":"追问并发实践场景"}
            """;

    private static final String ANALYSIS_SWITCH_MYSQL = """
            {"currentSkill":"Java","capabilityLevel":"L4","answerSummary":"给出了完整的排查思路","evidence":["结合项目讲述慢查询优化"],"evidenceSufficiency":"SUFFICIENT","strengths":["思路清晰"],"gaps":[],"suggestedNextAction":"SWITCH","followUpDirection":null,"nextSkill":"MySQL","nextLevel":"L2"}
            """;

    private static final String QUESTION_MYSQL_L2 = """
            {"currentSkill":"MySQL","capabilityLevel":"L2","question":"MySQL索引失效的常见场景有哪些？","questionType":"PRINCIPLE","reason":"考察MySQL原理"}
            """;

    private static final String QUESTION_TYPE_CHINESE_SUFFIX = """
            {"currentSkill":"Java","capabilityLevel":"L3","question":"请介绍你项目中的Java并发实践","questionType":"PROJECT项目实践","reason":"从简历项目切入"}
            """;

    private static final String QUESTION_TYPE_LOWERCASE = """
            {"currentSkill":"Java","capabilityLevel":"L3","question":"请介绍你项目中的Java并发实践","questionType":"project","reason":"从简历项目切入"}
            """;

    private static final String QUESTION_TYPE_CHINESE_ALIAS = """
            {"currentSkill":"Java","capabilityLevel":"L3","question":"请介绍你项目中的Java并发实践","questionType":"项目实践","reason":"从简历项目切入"}
            """;

    private static final String QUESTION_TYPE_UNKNOWN = """
            {"currentSkill":"Java","capabilityLevel":"L3","question":"请介绍你项目中的Java并发实践","questionType":"行为面试","reason":"从简历项目切入"}
            """;

    private static final String ANALYSIS_END = """
            {"currentSkill":"MySQL","capabilityLevel":"L2","answerSummary":"回答正确且完整","evidence":["列举多种索引失效场景"],"evidenceSufficiency":"SUFFICIENT","strengths":["基础扎实"],"gaps":[],"suggestedNextAction":"END","followUpDirection":null,"nextSkill":null,"nextLevel":null}
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FakeChatModel fakeChatModel;

    @Autowired
    private JsonMapper jsonMapper;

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
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private Long testUserId;

    @AfterEach
    void cleanupAiCallLogs() {
        // AI 调用日志由 REQUIRES_NEW 独立提交，不随本类 @Transactional 回滚；
        // 清理同样必须在独立事务中执行（直接删除会随测试事务回滚而失效）
        aiCallLogTestCleaner.deleteForUser(testUserId);
    }

    private String token;

    private Long jdVersionId;

    private Long resumeId;

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        String username = "flow_test_" + System.nanoTime();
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

        // 准备已完成 AI 解析的 JD
        JobDescription jd = new JobDescription();
        jd.setUserId(testUserId);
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
        jdVersionId = version.getId();
        JobDescriptionAnalysis jdAnalysis = new JobDescriptionAnalysis();
        jdAnalysis.setJobDescriptionVersionId(jdVersionId);
        jdAnalysis.setStatus(1);
        jdAnalysis.setAnalysisResult(JD_ANALYSIS_JSON);
        jdAnalysis.setModelName("test-model");
        jdAnalysis.setCreateTime(now);
        jdAnalysis.setUpdateTime(now);
        jobDescriptionAnalysisMapper.insert(jdAnalysis);

        // 准备已完成 AI 解析的简历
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

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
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
                .andExpect(jsonPath("$.data.status").value("INIT"))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("data").get("id").asText();
    }

    private String startSession(String sessionId) throws Exception {
        String response = mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data.skill").value("Java"))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("data").get("content").asText();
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

    @Test
    void fullInterviewFlow_followUpSwitchEnd() throws Exception {
        fakeChatModel.enqueueResponses(
                QUESTION_JAVA_L3, ANALYSIS_FOLLOW_UP,
                QUESTION_JAVA_L4, ANALYSIS_SWITCH_MYSQL,
                QUESTION_MYSQL_L2, ANALYSIS_END);

        String sessionId = createSession();
        startSession(sessionId);

        // 第一轮：回答 → FOLLOW_UP
        String status1 = submitAnswer(sessionId, "我了解一些Java并发的概念。");
        org.junit.jupiter.api.Assertions.assertEquals("FOLLOW_UP", status1);

        // 生成追问 → WAIT_ANSWER
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data.skill").value("Java"))
                .andExpect(jsonPath("$.data.level").value("L4"));

        // 第二轮：回答 → SWITCH（MySQL）
        String status2 = submitAnswer(sessionId, "线上慢查询时我会先定位SQL，用explain分析索引使用情况。");
        org.junit.jupiter.api.Assertions.assertEquals("SWITCH", status2);

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SWITCH"))
                .andExpect(jsonPath("$.data.currentSkill").value("MySQL"));

        // 生成切换题
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.skill").value("MySQL"))
                .andExpect(jsonPath("$.data.level").value("L2"));

        // 第三轮：回答 → END
        String status3 = submitAnswer(sessionId, "索引失效的场景包括最左前缀不满足、隐式类型转换、对索引列使用函数等。");
        org.junit.jupiter.api.Assertions.assertEquals("END", status3);

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("END"))
                .andExpect(jsonPath("$.data.endTime").isNotEmpty())
                .andExpect(jsonPath("$.data.answeredCount").value(3))
                .andExpect(jsonPath("$.data.analyzedSkills.length()").value(2));

        // 消息完整性：3题3答3分析，顺序正确
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/messages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(9))
                .andExpect(jsonPath("$.data[0].messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data[1].messageType").value("ANSWER"))
                .andExpect(jsonPath("$.data[2].messageType").value("ANALYSIS"))
                .andExpect(jsonPath("$.data[3].messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data[8].messageType").value("ANALYSIS"))
                .andExpect(jsonPath("$.data[2].structuredData.evidenceSufficiency").value("INSUFFICIENT"))
                .andExpect(jsonPath("$.data[8].structuredData.suggestedNextAction").value("END"));

        // END 后不能继续提交回答
        String body = jsonMapper.writeValueAsString(Map.of("content", "面试结束后再回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("当前状态不允许")));
    }

    @Test
    void submitAnswerTwice_withoutNextQuestion_rejectedAndNoExtraMessages() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3, ANALYSIS_FOLLOW_UP);
        String sessionId = createSession();
        startSession(sessionId);

        String firstStatus = submitAnswer(sessionId, "第一轮有效回答内容。");
        org.junit.jupiter.api.Assertions.assertEquals("FOLLOW_UP", firstStatus);

        // 同一 QUESTION 已被消费且尚未生成下一题：再次提交必须拒绝，不得新增消息
        String body = jsonMapper.writeValueAsString(Map.of("content", "重复提交同一题目的回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("当前状态不允许")));

        // 消息链保持 QUESTION → ANSWER → ANALYSIS 三条，无重复 ANSWER/ANALYSIS
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/messages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data[1].messageType").value("ANSWER"))
                .andExpect(jsonPath("$.data[2].messageType").value("ANALYSIS"));
    }

    @Test
    void startTwice_rejected() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3, QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("当前状态不允许")));
    }

    @Test
    void start_questionTypeChineseSuffix_normalized() throws Exception {
        // 真实模型常见变体：枚举 token + 中文后缀 → 归一为纯枚举
        fakeChatModel.enqueueResponses(QUESTION_TYPE_CHINESE_SUFFIX);
        String sessionId = createSession();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data.structuredData.questionType").value("PROJECT"));
    }

    @Test
    void start_questionTypeLowercase_normalized() throws Exception {
        // 小写枚举 → 归一为大写枚举
        fakeChatModel.enqueueResponses(QUESTION_TYPE_LOWERCASE);
        String sessionId = createSession();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data.structuredData.questionType").value("PROJECT"));
    }

    @Test
    void start_questionTypeChineseAlias_normalized() throws Exception {
        // 明确中文别名 → 映射为对应枚举
        fakeChatModel.enqueueResponses(QUESTION_TYPE_CHINESE_ALIAS);
        String sessionId = createSession();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data.structuredData.questionType").value("PROJECT"));
    }

    @Test
    void start_questionTypeUnknown_rejectedWithNoDirtyData() throws Exception {
        // 完全无法识别的值 → 保留原值，@Pattern 校验拒绝，失败零写入
        fakeChatModel.enqueueResponses(QUESTION_TYPE_UNKNOWN);
        String sessionId = createSession();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("questionType不合法")));

        // 会话仍为 INIT，无任何问题消息或部分状态写入
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INIT"));
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/messages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void start_aiFailure_leavesNoDirtyData() throws Exception {
        // AI 调用异常（非校验类）：会话仍为 INIT，无任何消息写入，可安全重试
        fakeChatModel.failWith(new RuntimeException("connection refused"));
        String sessionId = createSession();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("AI调用失败")));

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INIT"));
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/messages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void submitAnswerBeforeStart_rejected() throws Exception {
        String sessionId = createSession();
        String body = jsonMapper.writeValueAsString(Map.of("content", "提前回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("当前状态不允许")));
    }

    @Test
    void submitAnswer_aiFailure_leavesStateAndNoDirtyData() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);

        fakeChatModel.failWith(new RuntimeException("connection refused"));
        String body = jsonMapper.writeValueAsString(Map.of("content", "我的回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("AI调用失败")));

        // 状态仍为 WAIT_ANSWER，可安全重试；无 ANSWER/ANALYSIS 消息残留
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("WAIT_ANSWER"));
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/messages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].messageType").value("QUESTION"));
    }

    @Test
    void submitAnswer_blankContent_rejected() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);
        String body = jsonMapper.writeValueAsString(Map.of("content", "  "));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void submitAnswer_missingAnalysisField_leavesNoDirtyData() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);

        // 缺少 suggestedNextAction 字段
        fakeChatModel.respondWith("{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\",\"answerSummary\":\"摘要\"}");
        String body = jsonMapper.writeValueAsString(Map.of("content", "我的回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("缺少必要字段")));

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/messages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void submitAnswer_invalidCapabilityLevel_rejected_leavesNoDirtyData() throws Exception {
        // AI 返回无法归一化的能力等级 → 校验拒绝：回答零写入、状态保持 WAIT_ANSWER
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);

        fakeChatModel.respondWith("""
                {"currentSkill":"Java","capabilityLevel":"L9","answerSummary":"回答摘要","evidence":[],"evidenceSufficiency":"SUFFICIENT","strengths":[],"gaps":[],"suggestedNextAction":"FOLLOW_UP","followUpDirection":"方向","nextSkill":null,"nextLevel":null}
                """);
        String body = jsonMapper.writeValueAsString(Map.of("content", "我的回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("capabilityLevel必须是L1-L5")));

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("WAIT_ANSWER"));
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/messages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].messageType").value("QUESTION"));
    }

    @Test
    void aiSwitchToIllegalSkill_backendFallsBackToUnusedJdSkill() throws Exception {
        // AI 建议切换到不属于 JD 的技能 K8s → 后端应 fallback 到 MySQL（importance 中）
        String illegalSwitchAnalysis = """
                {"currentSkill":"Java","capabilityLevel":"L3","answerSummary":"充分","evidence":["e"],"evidenceSufficiency":"SUFFICIENT","strengths":[],"gaps":[],"suggestedNextAction":"SWITCH","followUpDirection":null,"nextSkill":"K8s","nextLevel":"L2"}
                """;
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3, illegalSwitchAnalysis, QUESTION_MYSQL_L2);
        String sessionId = createSession();
        startSession(sessionId);
        String status = submitAnswer(sessionId, "Java回答");
        org.junit.jupiter.api.Assertions.assertEquals("SWITCH", status);

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentSkill").value("MySQL"));
    }

    @Test
    void aiSuggestsEndTooEarly_backendForcesFollowUp() throws Exception {
        // 第 1 次有效回答就建议 END → 后端规则（最少 3 次有效回答 + high 全覆盖）拒绝，保底 FOLLOW_UP
        String earlyEndAnalysis = """
                {"currentSkill":"Java","capabilityLevel":"L3","answerSummary":"还可以","evidence":["e"],"evidenceSufficiency":"SUFFICIENT","strengths":[],"gaps":[],"suggestedNextAction":"END","followUpDirection":null,"nextSkill":null,"nextLevel":null}
                """;
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3, earlyEndAnalysis);
        String sessionId = createSession();
        startSession(sessionId);
        String status = submitAnswer(sessionId, "我的回答");
        org.junit.jupiter.api.Assertions.assertEquals("FOLLOW_UP", status);
    }

    @Test
    void listSessions_returnsSessionsWithJdTitleAndCount() throws Exception {
        String sessionId1 = createSession();
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        startSession(sessionId1);
        String sessionId2 = createSession();

        mockMvc.perform(authorized(get("/interview-sessions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(2))
                // id 倒序：后创建的会话在前
                .andExpect(jsonPath("$.data[0].id").value(Long.parseLong(sessionId2)))
                .andExpect(jsonPath("$.data[0].jdTitle").value("Java后端开发工程师"))
                .andExpect(jsonPath("$.data[0].status").value("INIT"))
                .andExpect(jsonPath("$.data[0].answeredCount").value(0))
                .andExpect(jsonPath("$.data[0].score").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data[1].id").value(Long.parseLong(sessionId1)))
                .andExpect(jsonPath("$.data[1].status").value("WAIT_ANSWER"))
                .andExpect(jsonPath("$.data[1].answeredCount").value(0));
    }

    @Test
    void listSessions_noSessions_returnsEmptyList() throws Exception {
        mockMvc.perform(authorized(get("/interview-sessions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void sessionNotFound_rejected() throws Exception {
        mockMvc.perform(authorized(get("/interview-sessions/999999")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
        mockMvc.perform(authorized(post("/interview-sessions/999999/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void createSession_invalidBindings_rejected() throws Exception {
        String body1 = jsonMapper.writeValueAsString(Map.of(
                "jdVersionId", 999999L, "resumeId", resumeId));
        mockMvc.perform(authorized(post("/interview-sessions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("JD版本不存在"));

        String body2 = jsonMapper.writeValueAsString(Map.of(
                "jdVersionId", jdVersionId, "resumeId", 999999L));
        mockMvc.perform(authorized(post("/interview-sessions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("简历不存在"));
    }

    @Test
    void start_jdNotAnalyzed_rejected() throws Exception {
        // 新 JD 无分析 → start 拒绝
        LocalDateTime now = LocalDateTime.now();
        JobDescription jd = new JobDescription();
        jd.setUserId(testUserId);
        jd.setCreateTime(now);
        jd.setUpdateTime(now);
        jobDescriptionMapper.insert(jd);
        JobDescriptionVersion version = new JobDescriptionVersion();
        version.setJobDescriptionId(jd.getId());
        version.setVersion(1);
        version.setTitle("未解析JD");
        version.setContent("内容");
        version.setStatus(0);
        version.setCreateTime(now);
        version.setUpdateTime(now);
        jobDescriptionVersionMapper.insert(version);

        String body = jsonMapper.writeValueAsString(Map.of(
                "jdVersionId", version.getId(), "resumeId", resumeId));
        String response = mockMvc.perform(authorized(post("/interview-sessions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        String sessionId = jsonMapper.readTree(response).get("data").get("id").asText();

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("尚未完成AI解析")));
    }

    @Test
    void manualEnd_thenNoMoreOperations() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/end")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("END"));

        // END 后：提交回答 / 下一题 / 再次结束 均被拒绝
        String body = jsonMapper.writeValueAsString(Map.of("content", "结束后回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/end")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void nextQuestion_inWaitAnswer_rejected() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("当前状态不允许")));
    }

    @Test
    void start_resumeNotAnalyzed_rejected() throws Exception {
        // 新简历无分析 → start 拒绝
        LocalDateTime now = LocalDateTime.now();
        Resume resume = new Resume();
        resume.setUserId(testUserId);
        resume.setContent("未解析简历");
        resume.setCreateTime(now);
        resume.setUpdateTime(now);
        resumeMapper.insert(resume);

        String body = jsonMapper.writeValueAsString(Map.of(
                "jdVersionId", jdVersionId, "resumeId", resume.getId()));
        String response = mockMvc.perform(authorized(post("/interview-sessions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        String sessionId = jsonMapper.readTree(response).get("data").get("id").asText();

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("尚未完成AI解析")));
    }

}
