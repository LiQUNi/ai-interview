package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.PracticeQuestion;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.PracticeQuestionMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 练习接口用户数据隔离集成测试：
 * 用户 A（BaseFlowTest 注册的测试用户）可生成/查询自己薄弱点的练习题；
 * 用户 B 查询或生成 A 薄弱点的练习题一律被拒，
 * 且越权生成不会触发 AI 调用、不产生任何写入。
 */
class PracticeIsolationApiTests extends BaseFlowTest {

    private static final String PRACTICE_JSON = """
            {"questions":[
              {"questionType":"CONCEPT","title":"Java内存模型核心概念","questionContent":"请解释Java内存模型的可见性、有序性与原子性。","trainingGoal":"掌握JMM核心概念","referenceAnswerPoints":["happens-before","volatile语义"]},
              {"questionType":"PRINCIPLE","title":"volatile实现原理","questionContent":"volatile如何保证可见性与有序性？","trainingGoal":"理解原理","referenceAnswerPoints":["内存屏障","MESI协议"]},
              {"questionType":"SCENARIO","title":"并发扣减库存场景","questionContent":"高并发下扣减库存如何避免超卖？给出方案并说明理由。","trainingGoal":"场景应用","referenceAnswerPoints":["乐观锁","分布式锁"]}
            ]}
            """;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private PracticeQuestionMapper practiceQuestionMapper;

    private String tokenB;

    @BeforeEach
    void setUpUserB() throws Exception {
        String username = "practice_iso_b_" + System.nanoTime();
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
    void userA_canGenerateAndQueryOwnPracticeQuestions() throws Exception {
        Long weakPointId = insertWeakPoint();
        fakeChatModel.enqueueResponses(PRACTICE_JSON);
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));

        mockMvc.perform(authorized(get("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));
    }

    @Test
    void userB_cannotQueryUserAPracticeQuestions() throws Exception {
        Long weakPointId = insertWeakPoint();
        mockMvc.perform(get("/weak-points/" + weakPointId + "/practice-questions")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("薄弱点不存在"));
    }

    @Test
    void userB_cannotGeneratePracticeForUserAWeakPoint() throws Exception {
        Long weakPointId = insertWeakPoint();
        mockMvc.perform(post("/weak-points/" + weakPointId + "/practice-questions")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("薄弱点不存在"));
    }

    @Test
    void userB_generateForUserA_noAiCall_noWrites() throws Exception {
        Long weakPointId = insertWeakPoint();
        // 若 B 的请求错误地通过了归属校验，将消费该入队响应并写库
        fakeChatModel.enqueueResponses(PRACTICE_JSON);

        mockMvc.perform(post("/weak-points/" + weakPointId + "/practice-questions")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("薄弱点不存在"));

        // 副作用断言：AI 未被调用、无练习写入
        assertEquals(0, fakeChatModel.getCallCount(), "越权生成不得触发 AI 调用");
        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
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
