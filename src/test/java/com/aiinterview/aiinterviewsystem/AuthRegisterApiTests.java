package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.User;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 用户注册接口集成测试：
 * 覆盖注册成功（密码非明文）、用户名重复、参数校验。
 * 使用真实 MySQL，测试事务回滚，不产生残留数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthRegisterApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private String registerBody(String username, String password) throws Exception {
        return jsonMapper.writeValueAsString(Map.of(
                "username", username,
                "password", password));
    }

    @Test
    void register_success_passwordNotPlaintext() throws Exception {
        String username = "reg_test_" + System.nanoTime();
        String rawPassword = "123456";

        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody(username, rawPassword)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.username").value(username));

        User stored = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, username));
        assertNotNull(stored, "数据库应存在注册用户");
        assertNotNull(stored.getPassword(), "密码列应有值");
        // 密码不是明文：与原始密码不同，且可通过 BCrypt 校验
        assertNotEquals(rawPassword, stored.getPassword(), "数据库不得保存明文密码");
        assertTrue(passwordEncoder.matches(rawPassword, stored.getPassword()),
                "保存的密码应能通过 BCrypt 校验");
    }

    @Test
    void register_duplicateUsername_fails() throws Exception {
        String username = "reg_dup_" + System.nanoTime();

        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody(username, "123456")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 第二次使用同一用户名注册应失败，且数据库仍只有一条记录
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody(username, "654321")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("用户名已存在"));

        Long count = userMapper.selectCount(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, username));
        assertEquals(1L, count, "重复注册不得产生第二条用户记录");
    }

    @Test
    void register_blankUsername_isRejected() throws Exception {
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody("  ", "123456")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("username不能为空"));
    }

    @Test
    void register_blankPassword_isRejected() throws Exception {
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody("reg_blank_" + System.nanoTime(), "")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("password不能为空"));
    }

    @Test
    void register_oversizeUsername_isRejected() throws Exception {
        String longUsername = "u".repeat(51);
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody(longUsername, "123456")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("username长度不能超过50"));
    }

}
