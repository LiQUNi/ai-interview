package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * JD 用户数据隔离集成测试：
 * 用户 A 创建 JD，用户 B 访问 A 的 JD 详情/分析/列表一律被拒绝；
 * 创建数据的 user_id 必须等于 JWT 中的用户 id；
 * 越权触发 AI 分析不得产生 AI 调用与分析写入（零副作用断言）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@Transactional
class JobDescriptionIsolationApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private FakeChatModel fakeChatModel;

    @Autowired
    private JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private String tokenA;

    private Long userIdA;

    private String tokenB;

    private Long userIdB;

    /** 最近一次 createJd 创建的 JD 版本 id（供副作用断言定位分析记录） */
    private Long jdVersionIdA;

    @AfterEach
    void cleanupAiCallLogs() {
        // AI 调用日志由 REQUIRES_NEW 独立提交，不随本类 @Transactional 回滚；
        // 清理同样必须在独立事务中执行（直接删除会随测试事务回滚而失效）
        aiCallLogTestCleaner.deleteForUser(userIdA);
        aiCallLogTestCleaner.deleteForUser(userIdB);
    }

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        JsonNode a = registerAndLogin("jd_iso_a_" + System.nanoTime());
        tokenA = a.get("token").asText();
        userIdA = a.get("userId").asLong();
        JsonNode b = registerAndLogin("jd_iso_b_" + System.nanoTime());
        tokenB = b.get("token").asText();
        userIdB = b.get("userId").asLong();
    }

    private JsonNode registerAndLogin(String username) throws Exception {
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
        return jsonMapper.readTree(login.getResponse().getContentAsString()).get("data");
    }

    private String createJd(String token) throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "title", "隔离测试JD",
                "content", "负责核心系统开发。"));
        MvcResult result = mockMvc.perform(post("/job-descriptions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        JsonNode data = jsonMapper.readTree(result.getResponse().getContentAsString()).get("data");
        // 记录最新版本 id，供越权 analyze 的"分析表零写入"断言使用
        jdVersionIdA = data.get("latestVersion").get("id").asLong();
        return data.get("id").asText();
    }

    @Test
    void createJd_belongsToJwtUser() throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "title", "归属校验JD",
                "content", "验证创建归属。"));
        MvcResult result = mockMvc.perform(post("/job-descriptions")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        JsonNode data = jsonMapper.readTree(result.getResponse().getContentAsString()).get("data");
        // 数据库中的 user_id 必须等于 JWT 中的用户 id
        assertEquals(userIdA, data.get("userId").asLong());
    }

    @Test
    void userB_cannotGetUserAJd() throws Exception {
        String jdId = createJd(tokenA);

        mockMvc.perform(get("/job-descriptions/" + jdId)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("JD不存在"));
    }

    @Test
    void userB_cannotAnalyzeUserAJd() throws Exception {
        String jdId = createJd(tokenA);

        // 归属校验失败发生在 AI 调用之前，直接返回拒绝
        mockMvc.perform(post("/job-descriptions/" + jdId + "/analyze")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("JD不存在"));

        // 副作用断言：越权分析不得触发 AI 调用、不得写入分析记录
        assertEquals(0, fakeChatModel.getCallCount(), "越权分析不得触发 AI 调用");
        assertEquals(0, jobDescriptionAnalysisMapper.selectCount(
                new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, jdVersionIdA)),
                "越权分析不得写入分析记录");
    }

    @Test
    void userB_cannotReadUserAJdAnalysis() throws Exception {
        String jdId = createJd(tokenA);

        mockMvc.perform(get("/job-descriptions/" + jdId + "/analysis")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("JD不存在"));
    }

    @Test
    void userB_listDoesNotContainUserAJd() throws Exception {
        String jdId = createJd(tokenA);

        String response = mockMvc.perform(get("/job-descriptions")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        JsonNode list = jsonMapper.readTree(response).get("data");
        for (JsonNode item : list) {
            assertNotEquals(jdId, item.get("id").asText(), "用户B列表不得包含用户A的JD");
        }
    }

}
