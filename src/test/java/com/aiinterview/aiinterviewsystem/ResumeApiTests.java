package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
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
 * 简历基础链路 + AI 解析集成测试：
 * 覆盖简历创建/查询、参数校验、AI 解析成功落库、失败无脏数据等场景。
 * 每个用例注册独立用户并以其 token 访问，归属用户完全来自认证上下文。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
// 假 Key 供 FakeChatModel 场景通过 DeepSeekAiProvider 的 Key 检查；不会发起真实外部调用
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
@Transactional
class ResumeApiTests {

    private static final String VALID_RESUME_JSON = """
            {
              "summary": "5年后端开发经验的Java工程师，熟悉分布式系统",
              "skills": ["Java", "Spring Boot", "MySQL", "Redis"],
              "experiences": [
                {"company": "某科技公司", "position": "高级后端工程师", "duration": "2022-2025", "description": "负责订单系统开发"}
              ],
              "projects": [
                {"name": "订单系统重构", "description": "重构核心订单链路", "responsibilities": ["设计分库分表方案"], "techStack": ["Java", "MySQL"], "highlights": ["QPS提升3倍"]}
              ],
              "evidence": [
                {"skill": "Java", "detail": "主导订单系统重构，QPS提升3倍"}
              ]
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FakeChatModel fakeChatModel;

    @Autowired
    private ResumeMapper resumeMapper;

    @Autowired
    private ResumeAnalysisMapper resumeAnalysisMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    @Autowired
    private JsonMapper jsonMapper;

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
        fakeChatModel.reset();
        String username = "resume_test_" + System.nanoTime();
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

    private String createResume() throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "content", "张三，5年后端开发经验，熟悉Java、Spring Boot、MySQL。"));
        String response = mockMvc.perform(authorized(post("/resumes"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("data").get("id").asText();
    }

    private Resume resumeById(String resumeId) {
        return resumeMapper.selectById(Long.valueOf(resumeId));
    }

    @Test
    void createResume_persists() throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "content", "李四，3年前端开发经验，熟悉Vue。"));
        mockMvc.perform(authorized(post("/resumes"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value(currentUserId))
                .andExpect(jsonPath("$.data.content").value("李四，3年前端开发经验，熟悉Vue。"))
                .andExpect(jsonPath("$.data.status").value(0));
    }

    @Test
    void createResume_blankContent_rejected() throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "content", " "));
        mockMvc.perform(authorized(post("/resumes"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void getResume_withoutAnalysis_returnsNullLatestAnalysis() throws Exception {
        String resumeId = createResume();
        mockMvc.perform(authorized(get("/resumes/" + resumeId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.content").isNotEmpty())
                .andExpect(jsonPath("$.data.status").value(0))
                .andExpect(jsonPath("$.data.latestAnalysis").isEmpty());
    }

    @Test
    void listResumes_returnsList() throws Exception {
        createResume();
        createResume();
        mockMvc.perform(authorized(get("/resumes")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].status").value(0));
    }

    @Test
    void analyze_success_persistsStructuredResult() throws Exception {
        String resumeId = createResume();
        fakeChatModel.respondWith(VALID_RESUME_JSON);

        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(1))
                .andExpect(jsonPath("$.data.analysisResult.summary")
                        .value(org.hamcrest.Matchers.containsString("后端")))
                .andExpect(jsonPath("$.data.analysisResult.skills.length()").value(4))
                .andExpect(jsonPath("$.data.analysisResult.projects[0].name").value("订单系统重构"))
                .andExpect(jsonPath("$.data.modelName").isNotEmpty());

        ResumeAnalysis analysis = resumeAnalysisMapper.selectOne(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getResumeId, Long.valueOf(resumeId)));
        assertNotNull(analysis);
        assertNotNull(analysis.getAnalysisResult());
        // 任务状态：0 → 1 → 2，错误摘要清空
        assertEquals(2, resumeById(resumeId).getStatus());
        assertNull(resumeById(resumeId).getErrorMessage());
    }

    @Test
    void analyze_failure_leavesNoDirtyData() throws Exception {
        String resumeId = createResume();
        fakeChatModel.failWith(new RuntimeException("500 Internal Server Error"));

        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("AI调用失败")));

        ResumeAnalysis analysis = resumeAnalysisMapper.selectOne(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getResumeId, Long.valueOf(resumeId)));
        assertNull(analysis);
        // 任务状态落 3 + 固定安全摘要（不含异常原文），且不产生分析脏数据
        assertEquals(3, resumeById(resumeId).getStatus());
        assertEquals("AI 解析失败，请稍后重试", resumeById(resumeId).getErrorMessage());
    }

    @Test
    void analyze_invalidStructure_leavesNoDirtyData() throws Exception {
        String resumeId = createResume();
        // 缺 summary（必要字段缺失）
        fakeChatModel.respondWith("{\"skills\":[\"Java\"]}");

        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("缺少必要字段")));

        ResumeAnalysis analysis = resumeAnalysisMapper.selectOne(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getResumeId, Long.valueOf(resumeId)));
        assertNull(analysis);
        // 结构无效：任务状态落 3 + 对应固定安全摘要
        assertEquals(3, resumeById(resumeId).getStatus());
        assertEquals("AI 解析结果结构不完整，请重试", resumeById(resumeId).getErrorMessage());
    }

    @Test
    void analyze_resumeNotFound_rejected() throws Exception {
        mockMvc.perform(authorized(post("/resumes/999999/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("简历不存在"));
    }

    @Test
    void analyze_notAttemptedFailure_stillEndsTaskAsFailed() throws Exception {
        // 旧构造器异常：attempted=false（未进入调用尝试）且错误类型缺失。
        // 任务已获取解析权，仍必须结束为失败并写入兜底摘要，不能卡在解析中。
        String resumeId = createResume();
        fakeChatModel.failWith(new AiServiceException("上下文序列化失败"));

        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("上下文序列化失败"));

        assertEquals(3, resumeById(resumeId).getStatus());
        assertEquals("解析失败，请稍后重试", resumeById(resumeId).getErrorMessage());
    }

    @Test
    void analyze_retryAfterFailure_succeedsAndClearsError() throws Exception {
        String resumeId = createResume();
        fakeChatModel.failWith(new RuntimeException("connection refused"));
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
        assertEquals(3, resumeById(resumeId).getStatus());
        assertNotNull(resumeById(resumeId).getErrorMessage());

        // 3 → 1 → 2：失败任务允许重新解析，成功后旧错误摘要被清空
        fakeChatModel.respondWith(VALID_RESUME_JSON);
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        assertEquals(2, resumeById(resumeId).getStatus());
        assertNull(resumeById(resumeId).getErrorMessage());
    }

    @Test
    void analyze_reanalyzeCompleted_createsNewAnalysis() throws Exception {
        String resumeId = createResume();
        fakeChatModel.respondWith(VALID_RESUME_JSON);
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        assertEquals(2, resumeById(resumeId).getStatus());

        // 2 → 1 → 2：允许重新解析已完成简历，追加分析记录，返回最新结果
        fakeChatModel.respondWith(VALID_RESUME_JSON);
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        assertEquals(2, resumeById(resumeId).getStatus());
        assertNull(resumeById(resumeId).getErrorMessage());
        assertEquals(2, resumeAnalysisMapper.selectCount(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getResumeId, Long.valueOf(resumeId))));
    }

    @Test
    void analyze_reanalyzeFailure_keepsHistoryAnalysis() throws Exception {
        String resumeId = createResume();
        fakeChatModel.respondWith(VALID_RESUME_JSON);
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 重新解析失败：保留历史分析记录，不得删除旧结果；任务进入 3
        fakeChatModel.failWith(new RuntimeException("connection refused"));
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(3, resumeById(resumeId).getStatus());
        assertEquals("AI 解析失败，请稍后重试", resumeById(resumeId).getErrorMessage());
        assertEquals(1, resumeAnalysisMapper.selectCount(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getResumeId, Long.valueOf(resumeId))));
    }

    @Test
    void analyze_claimConflict_doesNotCallAi() throws Exception {
        // 模拟另一请求已抢占解析权：直接置 1
        String resumeId = createResume();
        Resume resume = resumeById(resumeId);
        resume.setStatus(1);
        resumeMapper.updateById(resume);

        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message")
                        .value(org.hamcrest.Matchers.containsString("解析中")));

        // 未获取解析权：不得调用 AI，状态不被触碰
        assertEquals(0, fakeChatModel.getCallCount());
        assertEquals(1, resumeById(resumeId).getStatus());
        assertNull(resumeById(resumeId).getErrorMessage());
    }

    @Test
    void getAnalysis_afterAnalyze_returnsStructuredData() throws Exception {
        String resumeId = createResume();
        fakeChatModel.respondWith(VALID_RESUME_JSON);
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(authorized(get("/resumes/" + resumeId + "/analysis")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.analysisResult.summary")
                        .value(org.hamcrest.Matchers.containsString("后端")))
                .andExpect(jsonPath("$.data.status").value(1));
    }

}
