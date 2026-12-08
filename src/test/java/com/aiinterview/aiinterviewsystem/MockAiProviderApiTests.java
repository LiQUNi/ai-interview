package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.dto.CreateJobDescriptionDTO;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.service.JobDescriptionService;
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockAiProvider 端到端集成测试：
 * 通过测试配置 ai.provider=mock 选择 MockAiProvider（AiProviderConfig 条件装配），
 * 测试环境不依赖 FakeChatModel、DeepSeek 配置与任何外部模型服务。
 * 覆盖 JD 解析、简历解析、完整面试闭环（首题 → 追问 → 结束）与报告生成、
 * 练习生成，证明固定 Mock 响应满足现有业务全链路解析与校验要求。
 */
@SpringBootTest(properties = {
        "ai.provider=mock",
        // 事务性测试切同步执行器：报告在请求线程内完成、随测试事务回滚
        "ai.report.async=false"})
@AutoConfigureMockMvc
@Transactional
class MockAiProviderApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JobDescriptionService jobDescriptionService;

    @Autowired
    private JobDescriptionVersionMapper jobDescriptionVersionMapper;

    @Autowired
    private InterviewMessageMapper interviewMessageMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private String token;

    private Long currentUserId;

    @AfterEach
    void cleanupAiCallLogs() {
        // AI 调用日志由 REQUIRES_NEW 独立提交，不随本类 @Transactional 回滚；
        // 清理同样必须在独立事务中执行（直接删除会随测试事务回滚而失效）
        aiCallLogTestCleaner.deleteForUser(currentUserId);
    }

    @BeforeEach
    void setUp() throws Exception {
        String username = "mock_ai_test_" + System.nanoTime();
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
        JsonNode body = jsonMapper.readTree(login.getResponse().getContentAsString());
        token = body.get("data").get("token").asText();
        currentUserId = body.get("data").get("userId").asLong();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(currentUserId, null, List.of()));
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    // ==================== JD / 简历解析 ====================

    @Test
    void analyzeJd_mockStructuredResultPersisted() throws Exception {
        Long jdId = createJd();
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(1))
                .andExpect(jsonPath("$.data.analysisResult.position").value("Java后端开发工程师"))
                .andExpect(jsonPath("$.data.analysisResult.skills.length()").value(3))
                .andExpect(jsonPath("$.data.modelName").isNotEmpty());
    }

    @Test
    void analyzeResume_mockStructuredResultPersisted() throws Exception {
        String resumeId = createResume();
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.analysisResult.summary").value(containsString("Java")))
                .andExpect(jsonPath("$.data.analysisResult.skills.length()").value(4))
                .andExpect(jsonPath("$.data.analysisResult.projects[0].name").value("订单系统重构"));
    }

    // ==================== 完整面试闭环与报告 ====================

    @Test
    void interviewFlow_mockProvider_completesAndGeneratesReport() throws Exception {
        Long jdVersionId = prepareAnalyzedJdVersionId();
        String resumeId = prepareAnalyzedResumeId();

        String sessionResponse = mockMvc.perform(authorized(post("/interview-sessions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "jdVersionId", jdVersionId, "resumeId", Long.valueOf(resumeId)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("INIT"))
                .andReturn().getResponse().getContentAsString();
        String sessionId = jsonMapper.readTree(sessionResponse).get("data").get("id").asText();

        // 首题：Mock 问题生成（题面按后端指定的目标技能生成，正文包含技能名 → 出题一致性门禁通过）
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.messageType").value("QUESTION"))
                .andExpect(jsonPath("$.data.skill").value("Java"))
                .andExpect(jsonPath("$.data.content").value(containsString("Java")));

        String answerBody = jsonMapper.writeValueAsString(Map.of(
                "content", "我在项目中使用线程池与CompletableFuture处理并发任务。"));

        // Mock 建议动作固定为 END，但后端结束规则要求已答满 2 轮才放行：
        // 前两轮回答被保底转为 FOLLOW_UP，第三轮回答后结束
        for (int round = 1; round <= 3; round++) {
            String expectedStatus = round == 3 ? "END" : "FOLLOW_UP";
            mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                            .contentType(MediaType.APPLICATION_JSON).content(answerBody))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.status").value(expectedStatus));
            if (round < 3) {
                // 追问出题：Mock 再次生成问题
                mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.code").value(200))
                        .andExpect(jsonPath("$.data.messageType").value("QUESTION"));
            }
        }

        // 报告：Mock 评估响应回填上下文真实 messageId（后端严格校验通过）；
        // 同步执行器（测试）下生成接口返回最终状态 + 完整报告
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                .andExpect(jsonPath("$.data.report.totalScore").value(6.0))
                .andExpect(jsonPath("$.data.report.skillPerformance.length()").value(1))
                .andExpect(jsonPath("$.data.report.skillPerformance[0].skill").value("Java"))
                .andExpect(jsonPath("$.data.report.skillPerformance[0].score").value(7.0))
                .andExpect(jsonPath("$.data.report.evidenceRefs.length()").value(3))
                .andExpect(jsonPath("$.data.report.overallComment").isNotEmpty());

        List<Long> analysisIds = interviewMessageMapper.selectList(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                                .eq(InterviewMessage::getMessageType, "ANALYSIS")
                                .orderByAsc(InterviewMessage::getId))
                .stream()
                .map(InterviewMessage::getId)
                .toList();
        assertEquals(3, analysisIds.size());

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/scores")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].messageId").value(analysisIds.get(0)))
                .andExpect(jsonPath("$.data[0].score").value(7.0))
                .andExpect(jsonPath("$.data[1].messageId").value(analysisIds.get(1)))
                .andExpect(jsonPath("$.data[1].score").value(7.0))
                .andExpect(jsonPath("$.data[2].messageId").value(analysisIds.get(2)))
                .andExpect(jsonPath("$.data[2].score").value(7.0));
    }

    // ==================== 练习生成 ====================

    @Test
    void practiceGeneration_mockProvider_returnsThreeTypes() throws Exception {
        Long weakPointId = insertWeakPoint();
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].questionType").value("CONCEPT"))
                .andExpect(jsonPath("$.data[1].questionType").value("PRINCIPLE"))
                .andExpect(jsonPath("$.data[2].questionType").value("SCENARIO"))
                .andExpect(jsonPath("$.data[0].title").isNotEmpty())
                .andExpect(jsonPath("$.data[2].referenceAnswerPoints.length()").value(2));
    }

    // ==================== 数据准备辅助 ====================

    private Long createJd() {
        CreateJobDescriptionDTO dto = new CreateJobDescriptionDTO();
        dto.setTitle("Java后端开发工程师");
        dto.setContent("负责核心业务系统开发，要求熟悉 Java、Spring Boot、MySQL。");
        return jobDescriptionService.createJobDescription(dto).getId();
    }

    private Long prepareAnalyzedJdVersionId() throws Exception {
        Long jdId = createJd();
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        return jobDescriptionVersionMapper.selectOne(
                new LambdaQueryWrapper<JobDescriptionVersion>()
                        .eq(JobDescriptionVersion::getJobDescriptionId, jdId)
                        .orderByDesc(JobDescriptionVersion::getVersion)
                        .last("LIMIT 1")).getId();
    }

    private String createResume() throws Exception {
        String response = mockMvc.perform(authorized(post("/resumes"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "content", "张三，5年后端开发经验，熟悉Java、Spring Boot、MySQL、Redis。"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("data").get("id").asText();
    }

    private String prepareAnalyzedResumeId() throws Exception {
        String resumeId = createResume();
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        return resumeId;
    }

    private Long insertWeakPoint() {
        LocalDateTime now = LocalDateTime.now();
        WeakPoint weakPoint = new WeakPoint();
        weakPoint.setUserId(currentUserId);
        weakPoint.setSkill("Java");
        weakPoint.setWeaknessType("DEPTH");
        weakPoint.setDescription("Java原理深度不足");
        weakPoint.setEvidenceSummary("低分证据");
        weakPoint.setStatus(WeakPoint.STATUS_ACTIVE);
        weakPoint.setLowScoreCount(2);
        weakPoint.setHighScoreCount(0);
        weakPoint.setConsecutivePassCount(0);
        weakPoint.setCreateTime(now);
        weakPoint.setUpdateTime(now);
        weakPointMapper.insert(weakPoint);
        return weakPoint.getId();
    }

}
