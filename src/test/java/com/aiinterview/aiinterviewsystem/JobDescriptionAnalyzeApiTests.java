package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.dto.CreateJobDescriptionDTO;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.service.JobDescriptionService;
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.aiinterview.aiinterviewsystem.support.AiTestConfig;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * JD AI 解析链路集成测试：
 * 使用 FakeChatModel 覆盖成功、调用失败、空结果、非法结构、缺字段、fence 包裹等场景，
 * 并验证任务状态机（0/2/3 → 1 → 2/3，失败写入固定安全摘要）、
 * 解析权 CAS 竞争、重试/重新解析语义与用户数据隔离。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
// 假 Key 供 FakeChatModel 场景通过 DeepSeekAiProvider 的 Key 检查；不会发起真实外部调用
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
@Transactional
class JobDescriptionAnalyzeApiTests {

    private static final String VALID_JD_JSON = """
            {
              "position": "Java后端开发工程师",
              "positionLevel": "中级",
              "skills": [
                {"name": "Java", "importance": "高"},
                {"name": "Spring Boot", "importance": "高"},
                {"name": "MySQL", "importance": "中"}
              ],
              "requirements": ["3年以上Java开发经验", "熟悉分布式系统"],
              "testDirections": ["Java集合与并发原理", "Spring Boot自动装配机制"]
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private FakeChatModel fakeChatModel;

    @Autowired
    private JobDescriptionMapper jobDescriptionMapper;

    @Autowired
    private JobDescriptionVersionMapper jobDescriptionVersionMapper;

    @Autowired
    private JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    @Autowired
    private JobDescriptionService jobDescriptionService;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private String token;

    private Long currentUserId;

    private Long jdId;

    @AfterEach
    void cleanupAiCallLogs() {
        // AI 调用日志由 REQUIRES_NEW 独立提交，不随本类 @Transactional 回滚；
        // 清理同样必须在独立事务中执行（直接删除会随测试事务回滚而失效）
        aiCallLogTestCleaner.deleteForUser(currentUserId);
    }

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        String username = "jd_ai_test_" + System.nanoTime();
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

        CreateJobDescriptionDTO dto = new CreateJobDescriptionDTO();
        dto.setTitle("Java后端开发工程师");
        dto.setContent("负责核心业务系统开发，要求熟悉 Java、Spring Boot、MySQL。");
        jdId = jobDescriptionService.createJobDescription(dto).getId();
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    @Test
    void analyze_success_persistsStructuredResult() throws Exception {
        fakeChatModel.respondWith(VALID_JD_JSON);

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(1))
                .andExpect(jsonPath("$.data.analysisResult.position").value("Java后端开发工程师"))
                .andExpect(jsonPath("$.data.analysisResult.skills.length()").value(3))
                .andExpect(jsonPath("$.data.analysisResult.skills[0].name").value("Java"))
                .andExpect(jsonPath("$.data.modelName").isNotEmpty());

        // 数据库验证：analysis 行写入 json 列、版本状态更新为 2
        JobDescriptionAnalysis analysis = jobDescriptionAnalysisMapper.selectOne(
                new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .eq(JobDescriptionAnalysis::getJobDescriptionVersionId,
                                latestVersion().getId()));
        assertNotNull(analysis);
        assertEquals(1, analysis.getStatus());
        assertNotNull(analysis.getAnalysisResult());
        assertEquals("Java后端开发工程师", new tools.jackson.databind.json.JsonMapper()
                .readTree(analysis.getAnalysisResult()).get("position").asText());
        assertEquals(2, latestVersion().getStatus());
        assertNull(latestVersion().getErrorMessage());
    }

    @Test
    void analyze_aiFailure_leavesNoDirtyData() throws Exception {
        fakeChatModel.failWith(new RuntimeException("connection refused"));

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("AI调用失败")));

        // 失败任务落 3 + 固定安全摘要（不含异常原文），且不产生分析脏数据
        assertNull(latestAnalysis());
        assertEquals(3, latestVersion().getStatus());
        assertEquals("AI 解析失败，请稍后重试", latestVersion().getErrorMessage());
    }

    @Test
    void analyze_emptyResult_leavesNoDirtyData() throws Exception {
        fakeChatModel.respondWith("   ");

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("空结果")));

        assertNull(latestAnalysis());
        assertEquals(3, latestVersion().getStatus());
        assertEquals("AI 返回了空结果，请重试", latestVersion().getErrorMessage());
    }

    @Test
    void analyze_invalidJson_leavesNoDirtyData() throws Exception {
        fakeChatModel.respondWith("抱歉，我无法解析这份JD。");

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("JSON")));

        assertNull(latestAnalysis());
        assertEquals(3, latestVersion().getStatus());
        assertEquals("AI 返回内容格式异常，请重试", latestVersion().getErrorMessage());
    }

    @Test
    void analyze_missingField_leavesNoDirtyData() throws Exception {
        // 缺 position 字段（结构合法但必要字段缺失）
        fakeChatModel.respondWith("{\"skills\":[{\"name\":\"Java\",\"importance\":\"高\"}]}");

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("缺少必要字段")));

        assertNull(latestAnalysis());
        assertEquals(3, latestVersion().getStatus());
        assertEquals("AI 解析结果结构不完整，请重试", latestVersion().getErrorMessage());
    }

    @Test
    void analyze_fenceWrappedJson_succeeds() throws Exception {
        fakeChatModel.respondWith("```json\n" + VALID_JD_JSON + "\n```");

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.analysisResult.position").value("Java后端开发工程师"));
    }

    @Test
    void analyze_jdNotFound_rejected() throws Exception {
        mockMvc.perform(authorized(post("/job-descriptions/999999/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("JD不存在"));
    }

    @Test
    void getAnalysis_beforeAnalyze_returnsNullData() throws Exception {
        mockMvc.perform(authorized(get("/job-descriptions/" + jdId + "/analysis")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void getAnalysis_afterAnalyze_returnsStructuredData() throws Exception {
        fakeChatModel.respondWith(VALID_JD_JSON);
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(authorized(get("/job-descriptions/" + jdId + "/analysis")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.analysisResult.position").value("Java后端开发工程师"))
                .andExpect(jsonPath("$.data.status").value(1));
    }

    @Test
    void analyze_notAttemptedFailure_stillEndsTaskAsFailed() throws Exception {
        // 旧构造器异常：attempted=false（未进入调用尝试）且错误类型缺失。
        // 任务已获取解析权，仍必须结束为失败并写入兜底摘要，不能卡在解析中。
        fakeChatModel.failWith(new AiServiceException("上下文序列化失败"));

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("上下文序列化失败"));

        assertNull(latestAnalysis());
        assertEquals(3, latestVersion().getStatus());
        assertEquals("解析失败，请稍后重试", latestVersion().getErrorMessage());
    }

    @Test
    void analyze_retryAfterFailure_succeedsAndClearsError() throws Exception {
        fakeChatModel.failWith(new RuntimeException("connection refused"));
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
        assertEquals(3, latestVersion().getStatus());
        assertNotNull(latestVersion().getErrorMessage());

        // 3 → 1 → 2：失败任务允许重新解析，成功后旧错误摘要被清空
        fakeChatModel.respondWith(VALID_JD_JSON);
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        assertEquals(2, latestVersion().getStatus());
        assertNull(latestVersion().getErrorMessage());
        assertNotNull(latestAnalysis());
    }

    @Test
    void analyze_reanalyzeCompleted_createsNewAnalysis() throws Exception {
        fakeChatModel.respondWith(VALID_JD_JSON);
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        assertEquals(2, latestVersion().getStatus());

        // 2 → 1 → 2：允许重新解析已完成版本，新增分析记录，返回最新结果
        fakeChatModel.respondWith(VALID_JD_JSON);
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.analysisResult.position").value("Java后端开发工程师"));

        assertEquals(2, latestVersion().getStatus());
        assertNull(latestVersion().getErrorMessage());
        assertEquals(2, jobDescriptionAnalysisMapper.selectCount(
                new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, latestVersion().getId())));
    }

    @Test
    void analyze_reanalyzeFailure_keepsHistoryAnalysis() throws Exception {
        fakeChatModel.respondWith(VALID_JD_JSON);
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 重新解析失败：保留历史分析记录，不得删除旧结果；任务进入 3
        fakeChatModel.failWith(new RuntimeException("connection refused"));
        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(3, latestVersion().getStatus());
        assertEquals("AI 解析失败，请稍后重试", latestVersion().getErrorMessage());
        assertNotNull(latestAnalysis());
        assertEquals(1, jobDescriptionAnalysisMapper.selectCount(
                new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, latestVersion().getId())));
    }

    @Test
    void analyze_claimConflict_doesNotCallAi() throws Exception {
        // 模拟另一请求已抢占解析权：直接置 1
        JobDescriptionVersion version = latestVersion();
        version.setStatus(1);
        jobDescriptionVersionMapper.updateById(version);

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message")
                        .value(org.hamcrest.Matchers.containsString("解析中")));

        // 未获取解析权：不得调用 AI，状态不被触碰
        assertEquals(0, fakeChatModel.getCallCount());
        assertEquals(1, latestVersion().getStatus());
        assertNull(latestVersion().getErrorMessage());
    }

    @Test
    void analyze_otherUsersJd_rejected() throws Exception {
        // 注册第二个用户并尝试解析第一个用户的 JD：视为不存在，状态不受影响
        String otherUsername = "jd_ai_other_" + System.nanoTime();
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", otherUsername, "password", "123456"))))
                .andExpect(status().isOk());
        MvcResult otherLogin = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", otherUsername, "password", "123456"))))
                .andExpect(status().isOk())
                .andReturn();
        String otherToken = jsonMapper.readTree(otherLogin.getResponse().getContentAsString())
                .get("data").get("token").asText();

        mockMvc.perform(post("/job-descriptions/" + jdId + "/analyze")
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("JD不存在"));

        assertEquals(0, latestVersion().getStatus());
        assertEquals(0, fakeChatModel.getCallCount());
    }

    private JobDescriptionVersion latestVersion() {
        return jobDescriptionVersionMapper.selectOne(
                new LambdaQueryWrapper<JobDescriptionVersion>()
                        .eq(JobDescriptionVersion::getJobDescriptionId, jdId)
                        .orderByDesc(JobDescriptionVersion::getVersion)
                        .last("LIMIT 1"));
    }

    private JobDescriptionAnalysis latestAnalysis() {
        return jobDescriptionAnalysisMapper.selectOne(
                new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, latestVersion().getId())
                        .orderByDesc(JobDescriptionAnalysis::getId)
                        .last("LIMIT 1"));
    }

}
