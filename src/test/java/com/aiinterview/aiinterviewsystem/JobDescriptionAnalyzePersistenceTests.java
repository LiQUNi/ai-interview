package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.User;
import com.aiinterview.aiinterviewsystem.mapper.AiCallLogMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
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
 * JD 解析任务状态的事务边界与日志语义集成测试：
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
class JobDescriptionAnalyzePersistenceTests {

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
    private FakeChatModel fakeChatModel;

    @Autowired
    private JsonMapper jsonMapper;

    @MockitoSpyBean
    private JobDescriptionVersionMapper versionMapper;

    @MockitoSpyBean
    private JobDescriptionAnalysisMapper analysisMapper;

    @Autowired
    private JobDescriptionMapper jobDescriptionMapper;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private Long testUserId;

    private Long jdId;

    private Long versionId;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        String username = "jd_persist_test_" + System.nanoTime();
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
        version.setContent("负责核心业务系统开发，要求熟悉 Java、Spring Boot、MySQL。");
        version.setStatus(0);
        version.setCreateTime(now);
        version.setUpdateTime(now);
        versionMapper.insert(version);
        versionId = version.getId();
    }

    /**
     * 只清理本测试创建的用户及其 id 关联数据，绝不触碰既有数据。
     */
    @AfterEach
    void tearDown() {
        if (versionId != null) {
            analysisMapper.delete(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                    .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, versionId));
            versionMapper.deleteById(versionId);
        }
        if (jdId != null) {
            jobDescriptionMapper.deleteById(jdId);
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
        doReturn(0).when(versionMapper).markAnalysisSuccess(any(), any());
        fakeChatModel.respondWith(VALID_JD_JSON);

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500));

        assertEquals(0, analysisCount(), "分析记录必须随成功事务回滚");
        assertEquals(3, versionStatus());
        assertEquals("解析结果保存失败，请稍后重试", versionErrorMessage());
        // AI 调用成功：成功日志保留，不新增失败日志
        assertEquals(1, countLogs(AiCallLog.STATUS_SUCCESS));
        assertEquals(0, countLogs(AiCallLog.STATUS_FAILURE));
    }

    @Test
    void businessPersistFailure_keepsSuccessLogNoFailureLog() throws Exception {
        // 分析记录插入失败（数据库写入层异常）：AI 已成功，
        // 保留成功日志、不新增失败日志；任务进入 3 + 保存失败摘要；原异常继续传播
        doThrow(new RuntimeException("simulated insert failure")).when(analysisMapper)
                .insert(any(JobDescriptionAnalysis.class));
        fakeChatModel.respondWith(VALID_JD_JSON);

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500));

        assertEquals(0, analysisCount());
        assertEquals(3, versionStatus());
        assertEquals("解析结果保存失败，请稍后重试", versionErrorMessage());
        assertEquals(1, countLogs(AiCallLog.STATUS_SUCCESS));
        assertEquals(0, countLogs(AiCallLog.STATUS_FAILURE));
    }

    @Test
    void failureStatusUpdateError_propagatesOriginalException() throws Exception {
        // 失败状态更新本身异常：只记录服务端错误，不吞掉原始 AI 异常，
        // 客户端收到的仍是原始异常信息，任务停留在解析中（由运维确认后人工处理）
        doThrow(new RuntimeException("mark-failed-db-error")).when(versionMapper)
                .markAnalysisFailed(any(), any(), any());
        fakeChatModel.failWith(new RuntimeException("connection refused"));

        mockMvc.perform(authorized(post("/job-descriptions/" + jdId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("AI调用失败")));

        assertEquals(1, versionStatus());
        assertNull(versionErrorMessage());
        // AI 调用失败：按现有机制记录失败日志
        assertEquals(1, countLogs(AiCallLog.STATUS_FAILURE));
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    private long analysisCount() {
        return analysisMapper.selectCount(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, versionId));
    }

    private Integer versionStatus() {
        return versionMapper.selectById(versionId).getStatus();
    }

    private String versionErrorMessage() {
        return versionMapper.selectById(versionId).getErrorMessage();
    }

    private long countLogs(Integer status) {
        return aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getUserId, testUserId)
                .eq(AiCallLog::getScene, "JD_ANALYSIS")
                .eq(AiCallLog::getStatus, status));
    }

}
