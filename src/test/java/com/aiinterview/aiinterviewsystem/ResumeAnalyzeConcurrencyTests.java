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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 简历解析权竞争并发测试：
 * 两个请求并发解析同一简历时，解析权 CAS（0/2/3 → 1）保证最多一个请求成功，
 * 另一个收到冲突结果且不调用 AI；最终恰好一条分析记录、简历状态 2。
 *
 * 注意：本类刻意不继承 @Transactional 基类——
 * 事务测试包装下，测试线程插入的数据对 HTTP 请求线程（不同连接）不可见，
 * 并发测试必须在真实提交的数据上运行。
 * 每条测试自建独立的用户/简历数据，@AfterEach 按 id 精确清理，不触碰既有数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
class ResumeAnalyzeConcurrencyTests {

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

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private ResumeMapper resumeMapper;

    @Autowired
    private ResumeAnalysisMapper resumeAnalysisMapper;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private Long testUserId;

    private Long resumeId;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        String username = "resume_concurrency_test_" + System.nanoTime();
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
            resumeAnalysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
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
    void analyze_concurrentRequests_onlyOneWinsClaim() throws Exception {
        fakeChatModel.respondWith(VALID_RESUME_JSON);

        List<JsonNode> results = runConcurrently(this::performAnalyze, this::performAnalyze);

        // 恰好一个请求成功、一个请求因解析权冲突被拒绝
        long success = results.stream().filter(r -> r.get("code").asInt() == 200).count();
        long conflict = results.stream()
                .filter(r -> r.get("code").asInt() == 400 && r.get("message").asText().contains("解析中"))
                .count();
        assertEquals(1, success, "应恰好一个请求解析成功");
        assertEquals(1, conflict, "应恰好一个请求因解析权冲突被拒绝");

        // 最多一个请求成功获取解析权：单条分析记录 + 简历状态 2 + 无错误摘要
        assertEquals(1, resumeAnalysisMapper.selectCount(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getResumeId, resumeId)));
        Resume resume = resumeMapper.selectById(resumeId);
        assertEquals(2, resume.getStatus());
        assertNull(resume.getErrorMessage());

        // 失败方未调用 AI：只有赢家的一次成功调用日志
        assertEquals(1, aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getUserId, testUserId)
                .eq(AiCallLog::getScene, "RESUME_ANALYSIS")));
    }

    /**
     * 用 CountDownLatch 对齐并发请求的启动时刻，不依赖 sleep / 调度偶然性。
     * 解析权胜负由数据库行锁与 CAS 条件决定，任何交错下都满足断言的不变式。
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

    private JsonNode performAnalyze() {
        try {
            String response = mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                    .andReturn().getResponse().getContentAsString();
            return jsonMapper.readTree(response);
        } catch (Exception e) {
            throw new IllegalStateException("analyze 请求失败", e);
        }
    }

}
