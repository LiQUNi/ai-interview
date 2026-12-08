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
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 面试会话/消息用户数据隔离集成测试：
 * 用户 A 创建会话后，用户 B 查看详情、获取下一题、提交回答、结束面试、读取消息一律被拒绝；
 * 创建会话的 user_id 必须等于 JWT 用户；B 绑定 A 的 JD/简历创建会话也被拒绝。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InterviewSessionIsolationApiTests {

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
              "projects": [],
              "evidence": [{"skill": "Java", "detail": "主导订单系统重构"}]
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private InterviewMessageMapper interviewMessageMapper;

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

    private String tokenA;

    private Long userIdA;

    private String tokenB;

    private Long userIdB;

    @AfterEach
    void cleanupAiCallLogs() {
        // AI 调用日志由 REQUIRES_NEW 独立提交，不随本类 @Transactional 回滚；
        // 清理同样必须在独立事务中执行（直接删除会随测试事务回滚而失效）
        aiCallLogTestCleaner.deleteForUser(userIdA);
        aiCallLogTestCleaner.deleteForUser(userIdB);
    }

    private Long jdVersionIdA;

    private Long resumeIdA;

    @BeforeEach
    void setUp() throws Exception {
        JsonNode a = registerAndLogin("session_iso_a_" + System.nanoTime());
        tokenA = a.get("token").asText();
        userIdA = a.get("userId").asLong();
        JsonNode b = registerAndLogin("session_iso_b_" + System.nanoTime());
        tokenB = b.get("token").asText();
        userIdB = b.get("userId").asLong();

        // 通过 Mapper 为用户 A 准备已完成 AI 解析的 JD 与简历（绕过 API 流程，聚焦会话隔离）
        LocalDateTime now = LocalDateTime.now();
        JobDescription jd = new JobDescription();
        jd.setUserId(userIdA);
        jd.setCreateTime(now);
        jd.setUpdateTime(now);
        jobDescriptionMapper.insert(jd);
        JobDescriptionVersion version = new JobDescriptionVersion();
        version.setJobDescriptionId(jd.getId());
        version.setVersion(1);
        version.setTitle("隔离测试JD");
        version.setContent("JD原文");
        version.setStatus(2);
        version.setCreateTime(now);
        version.setUpdateTime(now);
        jobDescriptionVersionMapper.insert(version);
        jdVersionIdA = version.getId();
        JobDescriptionAnalysis jdAnalysis = new JobDescriptionAnalysis();
        jdAnalysis.setJobDescriptionVersionId(jdVersionIdA);
        jdAnalysis.setStatus(1);
        jdAnalysis.setAnalysisResult(JD_ANALYSIS_JSON);
        jdAnalysis.setModelName("test-model");
        jdAnalysis.setCreateTime(now);
        jdAnalysis.setUpdateTime(now);
        jobDescriptionAnalysisMapper.insert(jdAnalysis);

        Resume resume = new Resume();
        resume.setUserId(userIdA);
        resume.setContent("张三的简历原文");
        resume.setCreateTime(now);
        resume.setUpdateTime(now);
        resumeMapper.insert(resume);
        resumeIdA = resume.getId();
        ResumeAnalysis resumeAnalysis = new ResumeAnalysis();
        resumeAnalysis.setResumeId(resumeIdA);
        resumeAnalysis.setStatus(1);
        resumeAnalysis.setAnalysisResult(RESUME_ANALYSIS_JSON);
        resumeAnalysis.setModelName("test-model");
        resumeAnalysis.setCreateTime(now);
        resumeAnalysis.setUpdateTime(now);
        resumeAnalysisMapper.insert(resumeAnalysis);
    }

    private JsonNode registerAndLogin(String username) throws Exception {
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
        return jsonMapper.readTree(login.getResponse().getContentAsString()).get("data");
    }

    private String createSession(String token) throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "jdVersionId", jdVersionIdA,
                "resumeId", resumeIdA));
        MvcResult result = mockMvc.perform(post("/interview-sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        return jsonMapper.readTree(result.getResponse().getContentAsString()).get("data").get("id").asText();
    }

    @Test
    void createSession_belongsToJwtUser() throws Exception {
        String sessionId = createSession(tokenA);
        InterviewSession session = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertNotNull(session);
        // 数据库中的 user_id 必须等于 JWT 中的用户 id
        assertEquals(userIdA, session.getUserId());
    }

    @Test
    void userB_cannotBindUserAJdAndResume() throws Exception {
        // B 绑定 A 的 JD/简历创建会话 → 一律拒绝（不暴露资源存在性）
        String body = jsonMapper.writeValueAsString(Map.of(
                "jdVersionId", jdVersionIdA,
                "resumeId", resumeIdA));
        mockMvc.perform(post("/interview-sessions")
                        .header("Authorization", "Bearer " + tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("JD版本不存在"));
    }

    @Test
    void userB_cannotGetUserASession() throws Exception {
        String sessionId = createSession(tokenA);

        mockMvc.perform(get("/interview-sessions/" + sessionId)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void userB_cannotStartUserASession() throws Exception {
        String sessionId = createSession(tokenA);

        mockMvc.perform(post("/interview-sessions/" + sessionId + "/start")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void userB_cannotSubmitAnswerToUserASession() throws Exception {
        String sessionId = createSession(tokenA);

        String body = jsonMapper.writeValueAsString(Map.of("content", "偷看并答题"));
        mockMvc.perform(post("/interview-sessions/" + sessionId + "/answers")
                        .header("Authorization", "Bearer " + tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void userB_cannotRequestNextQuestionOfUserASession() throws Exception {
        String sessionId = createSession(tokenA);

        mockMvc.perform(post("/interview-sessions/" + sessionId + "/next-question")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void userB_cannotEndUserASession() throws Exception {
        String sessionId = createSession(tokenA);

        mockMvc.perform(post("/interview-sessions/" + sessionId + "/end")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void userB_cannotReadUserASessionMessages() throws Exception {
        String sessionId = createSession(tokenA);

        mockMvc.perform(get("/interview-sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void legacyBareMessageWriteEndpoint_isRemoved() throws Exception {
        String sessionId = createSession(tokenA);

        // 阶段 B：遗留裸消息写入接口已下线。任何登录用户（包括会话归属者）
        // 都不能再绕过状态机注入伪造消息，请求应命中"接口不存在"。
        String body = jsonMapper.writeValueAsString(Map.of(
                "sessionId", Long.valueOf(sessionId),
                "role", "USER",
                "content", "伪造消息"));
        mockMvc.perform(post("/interview-messages")
                        .header("Authorization", "Bearer " + tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("接口不存在"));

        // 接口不存在时不得产生任何消息写入（会话创建后尚未开始面试，消息数应为 0）
        assertEquals(0L, interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))).longValue());
    }

    @Test
    void userB_listDoesNotContainUserASession() throws Exception {
        String sessionId = createSession(tokenA);

        String response = mockMvc.perform(get("/interview-sessions")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        JsonNode list = jsonMapper.readTree(response).get("data");
        for (JsonNode item : list) {
            org.junit.jupiter.api.Assertions.assertNotEquals(sessionId, item.get("id").asText(),
                    "用户B列表不得包含用户A的会话");
        }
    }

}
