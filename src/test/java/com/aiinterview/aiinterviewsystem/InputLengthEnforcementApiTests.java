package com.aiinterview.aiinterviewsystem;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 输入长度上限的 API 级拦截测试：
 * 证明超限请求在进入 Service（进而调用 AI、写库、推进状态）之前就被 Bean Validation 拒绝。
 *
 * <p>断言依据：若校验未生效，回答接口会先返回业务错误"面试会话不存在"，
 * 简历/JD 接口则会发生真实写入。因此"返回 @Size 的错误提示 + 目标表行数不变"
 * 同时证明拦截发生在业务流程之前。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InputLengthEnforcementApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private org.springframework.ai.retry.autoconfigure.SpringAiRetryProperties retryProperties;

    private String token;

    @Test
    void springAiRetryIsExplicitlyDisabledInProductionConfig() {
        assertEquals(0, retryProperties.getMaxAttempts(),
                "application.yaml 必须显式关闭 Spring AI 默认重试（max-attempts=0 即单次尝试）");
    }

    @BeforeEach
    void setUp() throws Exception {
        String username = "length_test_" + System.nanoTime();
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
    }

    private long count(String table) {
        Long count = jdbcTemplate.queryForObject("select count(*) from " + table, Long.class);
        return count == null ? 0 : count;
    }

    @Test
    void oversizedAnswer_isRejectedBeforeAiAndAnyWrite() throws Exception {
        long aiCallsBefore = count("ai_call_log");
        long messagesBefore = count("interview_message");

        mockMvc.perform(post("/interview-sessions/999999999/answers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "a".repeat(2001)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("回答内容长度不能超过2000个字符"));

        assertEquals(aiCallsBefore, count("ai_call_log"), "超限回答不得产生任何 AI 调用");
        assertEquals(messagesBefore, count("interview_message"), "超限回答不得写入任何消息");
    }

    @Test
    void oversizedResume_isRejectedWithoutWrite() throws Exception {
        long resumesBefore = count("resume");

        mockMvc.perform(post("/resumes")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "a".repeat(16001)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("简历内容长度不能超过16000个字符"));

        assertEquals(resumesBefore, count("resume"), "超限简历不得写入数据库");
    }

    @Test
    void oversizedJd_isRejectedWithoutWrite() throws Exception {
        long jdBefore = count("job_description");

        mockMvc.perform(post("/job-descriptions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "title", "JD标题", "content", "a".repeat(16001)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("JD内容长度不能超过16000个字符"));

        assertEquals(jdBefore, count("job_description"), "超限 JD 不得写入数据库");
    }
}
