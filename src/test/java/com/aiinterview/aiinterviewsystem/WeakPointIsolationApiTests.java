package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 薄弱点接口用户数据隔离集成测试：
 * 用户 A（BaseFlowTest 注册的测试用户）可查看自己的列表与详情；
 * 用户 B 的列表为空（不泄漏 A 的数据）、查看 A 的详情一律视为不存在。
 */
class WeakPointIsolationApiTests extends BaseFlowTest {

    @Autowired
    private WeakPointMapper weakPointMapper;

    private String tokenB;

    @BeforeEach
    void setUpUserB() throws Exception {
        String username = "weak_iso_b_" + System.nanoTime();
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
        JsonNode data = jsonMapper.readTree(login.getResponse().getContentAsString()).get("data");
        tokenB = data.get("token").asText();
    }

    @Test
    void userA_canListOwnWeakPoints() throws Exception {
        insertWeakPoint();
        mockMvc.perform(authorized(get("/weak-points")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].skill").value("Java"))
                .andExpect(jsonPath("$.data[0].status").value("ACTIVE"));
    }

    @Test
    void userA_canGetOwnWeakPointDetail() throws Exception {
        Long weakPointId = insertWeakPoint();
        mockMvc.perform(authorized(get("/weak-points/" + weakPointId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(weakPointId))
                .andExpect(jsonPath("$.data.skill").value("Java"));
    }

    @Test
    void userB_listReturnsOwnEmptyList_notUserAData() throws Exception {
        insertWeakPoint();
        // B 的列表查询只返回 B 自己的数据（为空），不得泄漏 A 的薄弱点
        mockMvc.perform(get("/weak-points")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void userB_cannotGetUserAWeakPointDetail() throws Exception {
        Long weakPointId = insertWeakPoint();
        mockMvc.perform(get("/weak-points/" + weakPointId)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("薄弱点不存在"));
    }

    private Long insertWeakPoint() {
        LocalDateTime now = LocalDateTime.now();
        WeakPoint weakPoint = new WeakPoint();
        weakPoint.setUserId(testUserId);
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
