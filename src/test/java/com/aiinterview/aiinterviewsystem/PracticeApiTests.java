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

import java.time.LocalDateTime;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 练习接口集成测试：
 * 三类练习完整生成、幂等防重复、AI 失败与非法输出零写入、资源校验。
 */
class PracticeApiTests extends BaseFlowTest {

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

    @BeforeEach
    void setUpPractice() {
        // 基类已准备用户/JD/简历；此处无需额外操作
    }

    @Test
    void generate_threeTypes_completeWrite() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses(PRACTICE_JSON);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].questionType").value("CONCEPT"))
                .andExpect(jsonPath("$.data[1].questionType").value("PRINCIPLE"))
                .andExpect(jsonPath("$.data[2].questionType").value("SCENARIO"))
                .andExpect(jsonPath("$.data[0].title").isNotEmpty())
                .andExpect(jsonPath("$.data[2].referenceAnswerPoints.length()").value(2));

        mockMvc.perform(authorized(get("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3));

        assertEquals(3, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void regenerate_idempotent_noSecondAiCall() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses(PRACTICE_JSON);
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3));

        // 清空 AI 队列：若再次调用 AI 会因空响应失败 → 成功即证明未重复调用
        fakeChatModel.reset();
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));
        assertEquals(3, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void aiFailure_noPartialWrite() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.failWith(new RuntimeException("connection refused"));
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("AI调用失败")));
        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void incompleteTypes_rejected_noWrite() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"t1","questionContent":"c1","trainingGoal":"g1","referenceAnswerPoints":["p"]},
                  {"questionType":"PRINCIPLE","title":"t2","questionContent":"c2","trainingGoal":"g2","referenceAnswerPoints":["p"]}
                ]}
                """);
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("必须恰好3题")));
        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void duplicateTypes_rejected() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"t1","questionContent":"c1","trainingGoal":"g1","referenceAnswerPoints":["p"]},
                  {"questionType":"CONCEPT","title":"t2","questionContent":"c2","trainingGoal":"g2","referenceAnswerPoints":["p"]},
                  {"questionType":"PRINCIPLE","title":"t3","questionContent":"c3","trainingGoal":"g3","referenceAnswerPoints":["p"]}
                ]}
                """);
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("题型不完整")));
        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void missingField_rejected() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        // CONCEPT 题缺少 title
        fakeChatModel.enqueueResponses("""
                {"questions":[
                  {"questionType":"CONCEPT","questionContent":"c1"},
                  {"questionType":"PRINCIPLE","title":"t2","questionContent":"c2"},
                  {"questionType":"SCENARIO","title":"t3","questionContent":"c3"}
                ]}
                """);
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("title不能为空")));
        assertEquals(0, practiceQuestionMapper.selectCount(
                new LambdaQueryWrapper<PracticeQuestion>()
                        .eq(PracticeQuestion::getWeakPointId, weakPointId)));
    }

    @Test
    void closedWeakPoint_rejected() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_CLOSED);
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("已关闭")));
    }

    @Test
    void weakPointNotFound_rejected() throws Exception {
        mockMvc.perform(authorized(post("/weak-points/999999/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("薄弱点不存在"));
        mockMvc.perform(authorized(get("/weak-points/999999/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("薄弱点不存在"));
    }

    @Test
    void getPracticeQuestions_emptyBeforeGeneration() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        mockMvc.perform(authorized(get("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    private Long insertWeakPoint(String status) {
        LocalDateTime now = LocalDateTime.now();
        WeakPoint weakPoint = new WeakPoint();
        weakPoint.setUserId(testUserId);
        weakPoint.setSkill("Java");
        weakPoint.setWeaknessType("DEPTH");
        weakPoint.setDescription("Java原理深度不足");
        weakPoint.setEvidenceSummary("低分证据");
        weakPoint.setStatus(status);
        weakPoint.setLowScoreCount(2);
        weakPoint.setHighScoreCount(0);
        weakPoint.setConsecutivePassCount(0);
        weakPoint.setCreateTime(now);
        weakPoint.setUpdateTime(now);
        if (WeakPoint.STATUS_CLOSED.equals(status)) {
            weakPoint.setCloseTime(now);
        }
        weakPointMapper.insert(weakPoint);
        return weakPoint.getId();
    }

}
