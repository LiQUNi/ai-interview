package com.aiinterview.aiinterviewsystem.support;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.entity.User;
import com.aiinterview.aiinterviewsystem.mapper.AiCallLogMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 阶段 5 集成测试基类：
 * 复用阶段 4 面试闭环测试的同一套 Spring 上下文与 FakeChatModel，
 * 提供"准备用户/JD/简历、脚本化面试到 END、组装综合评分响应"等公共能力。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@TestPropertySource(properties = {
        "spring.ai.deepseek.api-key=test-key",
        // 事务性测试切同步执行器：报告在请求线程内完成、随测试事务回滚；
        // 异步线程既无法观察测试事务内的提交，又会阻塞在测试事务持有的行锁上
        "ai.report.async=false"})
@Transactional
public abstract class BaseFlowTest {

    protected static final String JD_ANALYSIS_JSON = """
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

    protected static final String RESUME_ANALYSIS_JSON = """
            {
              "summary": "5年后端开发经验的Java工程师",
              "skills": ["Java", "MySQL"],
              "experiences": [{"company": "某公司", "position": "后端工程师", "duration": "2021-2025", "description": "订单系统开发"}],
              "projects": [{"name": "订单系统重构", "description": "重构核心订单链路", "responsibilities": ["设计分库分表方案"], "techStack": ["Java", "MySQL"], "highlights": ["QPS提升3倍"]}],
              "evidence": [{"skill": "Java", "detail": "主导订单系统重构"}]
            }
            """;

    protected static final String QUESTION_JAVA_L3 = """
            {"currentSkill":"Java","capabilityLevel":"L3","question":"请介绍你项目中的Java并发实践","questionType":"PROJECT","reason":"从简历项目切入"}
            """;

    protected static final String ANALYSIS_FOLLOW_UP = """
            {"currentSkill":"Java","capabilityLevel":"L2","answerSummary":"回答停留在概念层面","evidence":[],"evidenceSufficiency":"INSUFFICIENT","strengths":[],"gaps":["缺少项目细节"],"suggestedNextAction":"FOLLOW_UP","followUpDirection":"追问其项目中并发问题的实际处理","nextSkill":null,"nextLevel":null}
            """;

    protected static final String QUESTION_JAVA_L4 = """
            {"currentSkill":"Java","capabilityLevel":"L4","question":"线上接口响应变慢，如何排查和优化？","questionType":"SCENARIO","reason":"追问并发实践场景"}
            """;

    protected static final String ANALYSIS_SWITCH_MYSQL = """
            {"currentSkill":"Java","capabilityLevel":"L4","answerSummary":"给出了完整的排查思路","evidence":["结合项目讲述慢查询优化"],"evidenceSufficiency":"SUFFICIENT","strengths":["思路清晰"],"gaps":[],"suggestedNextAction":"SWITCH","followUpDirection":null,"nextSkill":"MySQL","nextLevel":"L2"}
            """;

    protected static final String QUESTION_MYSQL_L2 = """
            {"currentSkill":"MySQL","capabilityLevel":"L2","question":"MySQL索引失效的常见场景有哪些？","questionType":"PRINCIPLE","reason":"考察MySQL原理"}
            """;

    protected static final String ANALYSIS_END = """
            {"currentSkill":"MySQL","capabilityLevel":"L2","answerSummary":"回答正确且完整","evidence":["列举多种索引失效场景"],"evidenceSufficiency":"SUFFICIENT","strengths":["基础扎实"],"gaps":[],"suggestedNextAction":"END","followUpDirection":null,"nextSkill":null,"nextLevel":null}
            """;

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected FakeChatModel fakeChatModel;

    @Autowired
    protected JsonMapper jsonMapper;

    @Autowired
    protected UserMapper userMapper;

    @Autowired
    protected JobDescriptionMapper jobDescriptionMapper;

    @Autowired
    protected JobDescriptionVersionMapper jobDescriptionVersionMapper;

    @Autowired
    protected JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    @Autowired
    protected ResumeMapper resumeMapper;

    @Autowired
    protected ResumeAnalysisMapper resumeAnalysisMapper;

    @Autowired
    protected InterviewMessageMapper interviewMessageMapper;

    @Autowired
    protected AiCallLogMapper aiCallLogMapper;

    @Autowired
    protected AiCallLogTestCleaner aiCallLogTestCleaner;

    protected Long testUserId;

    protected Long jdVersionId;

    protected Long resumeId;

    /**
     * 当前测试用户的 JWT token：所有会话流请求均以该用户身份执行，
     * 与下面通过 Mapper 准备的 JD/简历归属保持一致。
     */
    protected String testUserToken;

    @BeforeEach
    void setUpBase() throws Exception {
        fakeChatModel.reset();
        String username = "flow_test_" + System.nanoTime();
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
    void cleanupAiCallLogs() {
        // AI 调用日志由 REQUIRES_NEW 独立提交，不随本类 @Transactional 回滚；
        // 清理同样必须在独立事务中执行（直接删除会随测试事务回滚而失效）
        aiCallLogTestCleaner.deleteForUser(testUserId);
    }

    // ==================== 面试流公共操作 ====================

    protected MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + testUserToken);
    }

    protected String createSession() throws Exception {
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

    protected void startSession(String sessionId) throws Exception {
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"));
    }

    protected String submitAnswer(String sessionId, String answer) throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of("content", answer));
        String response = mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("data").get("status").asText();
    }

    protected void nextQuestion(String sessionId) throws Exception {
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"));
    }

    protected void endSession(String sessionId) throws Exception {
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/end")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("END"));
    }

    /**
     * 脚本化完成一场标准 3 轮面试（Java → Java 追问 → 切换 MySQL → END）。
     * 返回会话ID；随后可入队综合评分响应并调用报告接口。
     */
    protected String runInterviewToEnd() throws Exception {
        fakeChatModel.enqueueResponses(
                QUESTION_JAVA_L3, ANALYSIS_FOLLOW_UP,
                QUESTION_JAVA_L4, ANALYSIS_SWITCH_MYSQL,
                QUESTION_MYSQL_L2, ANALYSIS_END);
        String sessionId = createSession();
        startSession(sessionId);
        String status1 = submitAnswer(sessionId, "我了解一些Java并发的概念。");
        if (!"FOLLOW_UP".equals(status1)) {
            throw new IllegalStateException("期望FOLLOW_UP，实际 " + status1);
        }
        nextQuestion(sessionId);
        String status2 = submitAnswer(sessionId, "线上慢查询时我会先定位SQL，用explain分析索引使用情况。");
        if (!"SWITCH".equals(status2)) {
            throw new IllegalStateException("期望SWITCH，实际 " + status2);
        }
        nextQuestion(sessionId);
        String status3 = submitAnswer(sessionId, "索引失效的场景包括最左前缀不满足、隐式类型转换、对索引列使用函数等。");
        if (!"END".equals(status3)) {
            throw new IllegalStateException("期望END，实际 " + status3);
        }
        return sessionId;
    }

    /**
     * 查询会话的 ANALYSIS 消息ID（按时间升序），与三轮面试顺序对应 [Java, Java, MySQL]。
     */
    protected List<Long> analysisMessageIds(String sessionId) {
        return interviewMessageMapper.selectList(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                                .eq(InterviewMessage::getMessageType, "ANALYSIS")
                                .orderByAsc(InterviewMessage::getId))
                .stream()
                .map(InterviewMessage::getId)
                .toList();
    }

    // ==================== 综合评分响应组装 ====================

    /**
     * 组装一份完整合法的综合评分 JSON：
     * answerScores 与 messageIds 一一对应（score 由调用方指定），
     * 五维度分由 dimScores 按固定顺序 [技术深度, 问题解决, 项目真实性, 沟通表达, JD匹配] 指定。
     */
    protected String evaluationResponse(List<Long> messageIds, List<BigDecimal> scores, List<BigDecimal> dimScores)
            throws Exception {
        return evaluationResponse(messageIds, scores, dimScores, List.of("原理深度不足"), null);
    }

    /**
     * 组装综合评分 JSON 的完整重载：可自定义 weaknesses 与 weaknessSources（审计 F11-1）。
     *
     * @param weaknesses      根级 weaknesses 数组；为 null 时使用默认值
     * @param weaknessSources 根级 weaknessSources 数组；为 null 时不输出该字段（等价于历史模型输出）
     */
    protected String evaluationResponse(List<Long> messageIds, List<BigDecimal> scores, List<BigDecimal> dimScores,
                                        List<String> weaknesses, List<Map<String, Object>> weaknessSources)
            throws Exception {
        return evaluationResponse(messageIds, scores, dimScores, weaknesses, weaknessSources, null);
    }

    /**
     * 组装综合评分 JSON 的置信度重载（审计 F14-1）：可逐条指定 confidence。
     *
     * <p>用于固化"confidence 只表示评分证据置信度、不参与总分/等级/弱项/练习决策"这一约束：
     * 同一组分数配不同 confidence，报告结论必须完全一致。
     *
     * @param confidences 与 messageIds 一一对应的 confidence；为 null 时全部使用默认值 0.9
     */
    protected String evaluationResponse(List<Long> messageIds, List<BigDecimal> scores, List<BigDecimal> dimScores,
                                        List<String> weaknesses, List<Map<String, Object>> weaknessSources,
                                        List<BigDecimal> confidences)
            throws Exception {
        List<Map<String, Object>> answerScores = new ArrayList<>();
        for (int i = 0; i < messageIds.size(); i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", messageIds.get(i));
            item.put("score", scores.get(i));
            item.put("confidence", confidences == null || confidences.size() <= i
                    ? new BigDecimal("0.9")
                    : confidences.get(i));
            item.put("reasoning", "根据回答中的证据评分");
            item.put("strengths", List.of("表达清晰"));
            item.put("weaknesses", List.of("细节不足"));
            item.put("evidence", List.of("回答证据点"));
            answerScores.add(item);
        }
        String[] dimKeys = {"technicalDepth", "problemSolving", "projectAuthenticity", "communication", "jdFit"};
        Map<String, Object> dims = new LinkedHashMap<>();
        for (int i = 0; i < dimKeys.length; i++) {
            Map<String, Object> dim = new LinkedHashMap<>();
            dim.put("score", dimScores.get(i));
            dim.put("explanation", "维度评分依据");
            dims.put(dimKeys[i], dim);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("answerScores", answerScores);
        root.put("dimensionScores", dims);
        // 审计 F-05：项目真实性可核验性判定。缺失会被后端策略按 INSUFFICIENT_MATERIAL 中性化为 5 分，
        // 从而改变总分断言；测试简历均带 description/highlights/responsibilities，故此处为 VERIFIABLE。
        root.put("projectVerifiability", "VERIFIABLE");
        root.put("skillPerformance", List.of());
        Map<String, Object> jdMatch = new LinkedHashMap<>();
        jdMatch.put("score", dimScores.get(4));
        jdMatch.put("comment", "整体与JD匹配");
        root.put("jdMatch", jdMatch);
        root.put("overallComment", "总体表现中等，技术基础尚可");
        root.put("strengths", List.of("基础概念清楚"));
        root.put("weaknesses", weaknesses == null ? List.of("原理深度不足") : weaknesses);
        if (weaknessSources != null) {
            root.put("weaknessSources", weaknessSources);
        }
        root.put("suggestions", List.of("加强原理学习"));
        return jsonMapper.writeValueAsString(root);
    }

    /**
     * 完成一场标准面试并生成报告：三轮回答（Java, Java, MySQL）分别给出评分。
     */
    protected String completeSessionWithReport(BigDecimal javaScore1, BigDecimal javaScore2, BigDecimal mysqlScore)
            throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(javaScore1, javaScore2, mysqlScore),
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
                        new BigDecimal("6.0"), new BigDecimal("6.0"))));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        return sessionId;
    }

}
