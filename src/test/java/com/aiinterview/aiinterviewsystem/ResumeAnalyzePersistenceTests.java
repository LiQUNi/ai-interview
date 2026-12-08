package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.AiCallLogMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 简历解析任务状态的事务边界与日志语义集成测试：
 * 验证"成功事务原子性（CAS 未命中整体回滚）"、"AI 成功但业务持久化失败时
 * 保留成功日志且不新增失败日志"、"失败状态更新异常时继续传播原始异常"。
 *
 * 注意：本类刻意脱离测试事务（NOT_SUPPORTED）——
 * AI 调用日志由 REQUIRES_NEW 独立提交，事务测试的 REPEATABLE_READ 快照读不到
 * 已独立提交的行，必须脱离测试事务才能断言日志内容；
 * 数据由 @AfterEach 按测试创建的 id 精确清理，不触碰既有数据。
 * Mapper 用 @MockitoSpyBean 包装（默认委托真实实现），仅对被测场景做定点打桩。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ResumeAnalyzePersistenceTests {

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
    private JsonMapper jsonMapper;

    @MockitoSpyBean
    private ResumeMapper resumeMapper;

    @MockitoSpyBean
    private ResumeAnalysisMapper analysisMapper;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private Long testUserId;

    private Long resumeId;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        String username = "resume_persist_test_" + System.nanoTime();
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
        Resume resume = new Resume();
        resume.setUserId(testUserId);
        resume.setContent("张三，5年后端开发经验，熟悉Java、Spring Boot、MySQL。");
        resume.setStatus(0);
        resume.setCreateTime(now);
        resume.setUpdateTime(now);
        resumeMapper.insert(resume);
        resumeId = resume.getId();
    }

    /**
     * 只清理本测试创建的用户及其 id 关联数据，绝不触碰既有数据。
     */
    @AfterEach
    void tearDown() {
        if (resumeId != null) {
            analysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
                    .eq(ResumeAnalysis::getResumeId, resumeId));
            resumeMapper.deleteById(resumeId);
        }
        if (testUserId != null) {
            // AI 调用日志由 REQUIRES_NEW 独立提交，统一经测试清理组件在独立事务中删除
            aiCallLogTestCleaner.deleteForUser(testUserId);
            userMapper.deleteById(testUserId);
        }
    }

    @Test
    void successCasMiss_rollsBackAnalysisInsert() throws Exception {
        // 成功 CAS 未命中（模拟状态被并发改变）：分析记录必须随事务整体回滚，
        // 不留"新增分析结果但状态未更新"的半成品
        doReturn(0).when(resumeMapper).markAnalysisSuccess(any(), any());
        fakeChatModel.respondWith(VALID_RESUME_JSON);

        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500));

        assertEquals(0, analysisCount(), "分析记录必须随成功事务回滚");
        assertEquals(3, resumeStatus());
        assertEquals("解析结果保存失败，请稍后重试", resumeErrorMessage());
        // AI 调用成功：成功日志保留，不新增失败日志
        assertEquals(1, countLogs(AiCallLog.STATUS_SUCCESS));
        assertEquals(0, countLogs(AiCallLog.STATUS_FAILURE));
    }

    @Test
    void businessPersistFailure_keepsSuccessLogNoFailureLog() throws Exception {
        // 分析记录插入失败（数据库写入层异常）：AI 已成功，
        // 保留成功日志、不新增失败日志；任务进入 3 + 保存失败摘要；原异常继续传播
        doThrow(new RuntimeException("simulated insert failure")).when(analysisMapper)
                .insert(any(ResumeAnalysis.class));
        fakeChatModel.respondWith(VALID_RESUME_JSON);

        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500));

        assertEquals(0, analysisCount());
        assertEquals(3, resumeStatus());
        assertEquals("解析结果保存失败，请稍后重试", resumeErrorMessage());
        assertEquals(1, countLogs(AiCallLog.STATUS_SUCCESS));
        assertEquals(0, countLogs(AiCallLog.STATUS_FAILURE));
    }

    @Test
    void failureStatusUpdateError_propagatesOriginalException() throws Exception {
        // 失败状态更新本身异常：只记录服务端错误，不吞掉原始 AI 异常，
        // 客户端收到的仍是原始异常信息，任务停留在解析中（由运维确认后人工处理）
        doThrow(new RuntimeException("mark-failed-db-error")).when(resumeMapper)
                .markAnalysisFailed(any(), any(), any());
        fakeChatModel.failWith(new RuntimeException("connection refused"));

        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("AI调用失败")));

        assertEquals(1, resumeStatus());
        assertNull(resumeErrorMessage());
        // AI 调用失败：按现有机制记录失败日志
        assertEquals(1, countLogs(AiCallLog.STATUS_FAILURE));
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    private long analysisCount() {
        return analysisMapper.selectCount(new LambdaQueryWrapper<ResumeAnalysis>()
                .eq(ResumeAnalysis::getResumeId, resumeId));
    }

    private Integer resumeStatus() {
        return resumeMapper.selectById(resumeId).getStatus();
    }

    private String resumeErrorMessage() {
        return resumeMapper.selectById(resumeId).getErrorMessage();
    }

    private long countLogs(Integer status) {
        return aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getUserId, testUserId)
                .eq(AiCallLog::getScene, "RESUME_ANALYSIS")
                .eq(AiCallLog::getStatus, status));
    }

}
