package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 薄弱点接口集成测试：
 * 单场形成、跨场改善与关闭、关闭后再开新周期、重复报告不重复计数、
 * 连续通过中断、状态过滤与异常参数。
 */
class WeakPointApiTests extends BaseFlowTest {

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Test
    void singleSession_twoLowScores_formsWeakPoint() throws Exception {
        // 同一场面试 Java 两次低分 → 形成薄弱点；MySQL 8 分不形成
        completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));

        mockMvc.perform(authorized(get("/weak-points")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].skill").value("Java"))
                .andExpect(jsonPath("$.data[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.data[0].weaknessType").value("DEPTH"))
                .andExpect(jsonPath("$.data[0].lowScoreCount").value(2))
                .andExpect(jsonPath("$.data[0].lastScoreValue").value(5.0));
    }

    @Test
    void crossSession_improvementTrend_thenClose() throws Exception {
        // 场1：Java 两次低分 → ACTIVE
        completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));
        // 场2：Java 两次高分 → IMPROVING（高=2，连续通过=2）
        completeSessionWithReport(new BigDecimal("8.0"), new BigDecimal("8.0"), new BigDecimal("8.0"));
        mockMvc.perform(authorized(get("/weak-points")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("IMPROVING"))
                .andExpect(jsonPath("$.data[0].highScoreCount").value(2))
                .andExpect(jsonPath("$.data[0].consecutivePassCount").value(2));
        // 场3：Java 再得高分 → 第 3 次连续通过时立即关闭（F11-2：逐条处理，关闭后不再接收评分）
        String session3 = completeSessionWithReport(new BigDecimal("8.0"), new BigDecimal("8.0"), new BigDecimal("8.0"));
        mockMvc.perform(authorized(get("/weak-points")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("CLOSED"))
                .andExpect(jsonPath("$.data[0].closeTime").isNotEmpty())
                .andExpect(jsonPath("$.data[0].consecutivePassCount").value(3));
        // 关闭后同一批的第 4 个高分不得再归属已关闭周期：进入新周期 PENDING 累计（低分未达 2，不建新行）
        assertEquals(1, weakPointMapper.selectCount(
                new LambdaQueryWrapper<WeakPoint>().eq(WeakPoint::getUserId, testUserId)),
                "关闭后不得继续归属旧周期，也不得在低分未达阈值时新建周期");
        List<AnswerScore> javaScores = answerScoreMapper.selectList(
                new LambdaQueryWrapper<AnswerScore>()
                        .eq(AnswerScore::getSessionId, Long.valueOf(session3))
                        .eq(AnswerScore::getSkill, "Java")
                        .orderByAsc(AnswerScore::getId));
        assertEquals(2, javaScores.size());
        assertEquals(AnswerScore.AGGREGATION_ASSIGNED, javaScores.get(0).getAggregationState(),
                "第 3 个连续高分归属当前周期并触发关闭");
        assertEquals(AnswerScore.AGGREGATION_PENDING, javaScores.get(1).getAggregationState(),
                "关闭后的第 4 个高分必须留在新周期的 PENDING，不得归属已关闭周期");
        assertNull(javaScores.get(1).getWeakPointId());
    }

    @Test
    void reopenAfterClose_newLowScores_startNewPeriod() throws Exception {
        completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));
        completeSessionWithReport(new BigDecimal("8.0"), new BigDecimal("8.0"), new BigDecimal("8.0"));
        completeSessionWithReport(new BigDecimal("8.0"), new BigDecimal("8.0"), new BigDecimal("8.0"));
        // 已 CLOSED
        mockMvc.perform(authorized(get("/weak-points")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("CLOSED"));
        // 关闭后再两次低分 → 开启新周期（新 ACTIVE 行，旧 CLOSED 保留为历史）
        completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));
        mockMvc.perform(authorized(get("/weak-points")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.data[0].lowScoreCount").value(2))
                .andExpect(jsonPath("$.data[1].status").value("CLOSED"));
    }

    @Test
    void repeatedReport_doesNotDoubleCount() throws Exception {
        String sessionId = completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));
        // 重复生成报告（AI 队列已清空，成功即证明未重复调用 AI）
        fakeChatModel.reset();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        List<WeakPoint> rows = weakPointMapper.selectList(
                new LambdaQueryWrapper<WeakPoint>().eq(WeakPoint::getUserId, testUserId));
        assertEquals(1, rows.size());
        assertEquals(2, rows.get(0).getLowScoreCount());
        assertEquals(Integer.valueOf(0), rows.get(0).getHighScoreCount());
    }

    @Test
    void lowScore_interruptsPassStreak() throws Exception {
        completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));
        completeSessionWithReport(new BigDecimal("8.0"), new BigDecimal("8.0"), new BigDecimal("8.0"));
        // 场3：先低分（中断连续通过），再高分 → 连续通过回到 1，低分累计 3
        completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("8.0"), new BigDecimal("8.0"));
        mockMvc.perform(authorized(get("/weak-points")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("IMPROVING"))
                .andExpect(jsonPath("$.data[0].lowScoreCount").value(3))
                .andExpect(jsonPath("$.data[0].consecutivePassCount").value(1));
    }

    @Test
    void listWeakPoints_statusFilter() throws Exception {
        completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));
        mockMvc.perform(authorized(get("/weak-points")).param("status", "ACTIVE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
        mockMvc.perform(authorized(get("/weak-points")).param("status", "CLOSED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void listWeakPoints_invalidStatus_rejected() throws Exception {
        mockMvc.perform(authorized(get("/weak-points")).param("status", "UNKNOWN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("状态不合法")));
    }

    @Test
    void getWeakPoint_detailAndNotFound() throws Exception {
        completeSessionWithReport(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));
        WeakPoint row = weakPointMapper.selectOne(
                new LambdaQueryWrapper<WeakPoint>().eq(WeakPoint::getUserId, testUserId));
        assertNotNull(row);
        mockMvc.perform(authorized(get("/weak-points/" + row.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.skill").value("Java"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.description").value(containsString("Java")));

        mockMvc.perform(authorized(get("/weak-points/999999")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("薄弱点不存在"));
    }

    @Test
    void noReport_noWeakPoint() throws Exception {
        // 未生成报告：无评分 → 无薄弱点
        mockMvc.perform(authorized(get("/weak-points")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        assertNull(weakPointMapper.selectOne(
                new LambdaQueryWrapper<WeakPoint>().eq(WeakPoint::getUserId, testUserId)));
    }

}
