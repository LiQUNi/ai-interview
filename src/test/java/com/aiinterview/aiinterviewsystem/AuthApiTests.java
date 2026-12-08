package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.security.JwtTokenProvider;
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

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 认证链路集成测试：登录成功（token 可解析）、密码错误、未知用户名、
 * 无 token 访问受保护接口返回 401、带 token 访问后 SecurityContext 存在当前用户。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    private String json(String username, String password) throws Exception {
        return jsonMapper.writeValueAsString(Map.of(
                "username", username,
                "password", password));
    }

    private Long register(String username, String password) throws Exception {
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(username, password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        // 通过登录接口拿 userId，避免直接查询数据库
        MvcResult result = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(username, password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        return body.get("data").get("userId").asLong();
    }

    @Test
    void login_success_returnsParsableToken() throws Exception {
        String username = "auth_test_" + System.nanoTime();
        register(username, "123456");

        MvcResult result = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(username, "123456")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.username").value(username))
                .andReturn();

        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        String token = body.get("data").get("token").asText();
        Long userId = body.get("data").get("userId").asLong();
        assertTrue(token != null && !token.isBlank(), "登录成功应返回 token");
        // token 可解析且 userId 与登录返回一致
        assertEquals(userId, jwtTokenProvider.parseUserId(token));
    }

    @Test
    void login_wrongPassword_fails() throws Exception {
        String username = "auth_wrong_" + System.nanoTime();
        register(username, "123456");

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(username, "wrong-password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("用户名或密码错误"));
    }

    @Test
    void login_unknownUsername_failsWithSameMessage() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json("no_such_user_" + System.nanoTime(), "123456")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("用户名或密码错误"));
    }

    @Test
    void protectedEndpoint_withoutToken_returns401() throws Exception {
        // 覆盖测试默认认证头：Authorization 为空 → 未认证
        mockMvc.perform(get("/job-descriptions").header("Authorization", ""))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void protectedEndpoint_withInvalidToken_returns401() throws Exception {
        mockMvc.perform(get("/job-descriptions").header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void protectedEndpoint_withToken_returns200() throws Exception {
        String username = "auth_ctx_" + System.nanoTime();
        register(username, "123456");

        MvcResult login = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(username, "123456")))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = jsonMapper.readTree(login.getResponse().getContentAsString());
        String token = body.get("data").get("token").asText();

        // 带合法 token 的请求通过认证（过滤器写入 SecurityContext 的验证见
        // JwtAuthenticationFilterTests / CurrentUserProviderTests）
        mockMvc.perform(get("/job-descriptions").param("userId", "1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void login_blankUsername_isRejected() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(" ", "123456")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("username不能为空"));
    }

}
