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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * confidence 语义边界测试（审计 F14-1 / F14-2）。
 *
 * <p>约束：confidence 只表示"这条评分所依据的回答证据是否充分"，
 * <b>不参与总分、能力等级、弱项判定与练习推荐的计算</b>。
 *
 * <p>因此本类用"同一组分数 + 极端不同的 confidence"来验证结论完全一致：
 * 若任一结论随 confidence 变化，说明 confidence 泄漏进了决策链路，测试即失败。
 */
class FourthGroupConfidenceSemanticsTests extends BaseFlowTest {

    /** 极端低置信度：仍必须产出与其他置信度完全相同的结论。 */
    private static final BigDecimal VERY_LOW_CONFIDENCE = new BigDecimal("0.01");

    /** 极端高置信度。 */
    private static final BigDecimal VERY_HIGH_CONFIDENCE = new BigDecimal("0.99");

    /** 五维度分全为 6.0 → 加权总分恒为 6.0（权重和为 1）。 */
    private static final List<BigDecimal> DIM_SCORES = List.of(
            new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
            new BigDecimal("6.0"), new BigDecimal("6.0"));

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    /**
     * F14-1 核心：同一组分数配极端不同的 confidence，总分与五维度分必须完全相同。
     */
    @Test
    void confidenceDoesNotAffectTotalScoreOrDimensions() throws Exception {
        String lowConfidenceSession = completeSessionWithConfidences(
                List.of(new BigDecimal("4.0"), new BigDecimal("4.0"), new BigDecimal("4.0")),
                List.of(VERY_LOW_CONFIDENCE, VERY_LOW_CONFIDENCE, VERY_LOW_CONFIDENCE));

        String highConfidenceSession = completeSessionWithConfidences(
                List.of(new BigDecimal("4.0"), new BigDecimal("4.0"), new BigDecimal("4.0")),
                List.of(VERY_HIGH_CONFIDENCE, VERY_HIGH_CONFIDENCE, VERY_HIGH_CONFIDENCE));

        // 两场都必须是 6.0：confidence 极低不得拉低总分，极高也不得抬高
        assertReportTotalScore(lowConfidenceSession, 6.0);
        assertReportTotalScore(highConfidenceSession, 6.0);
    }

    /**
     * F14-1：能力等级由 AI 给出、后端不改写，confidence 不得参与等级判定。
     */
    @Test
    void confidenceDoesNotAffectCapabilityLevel() throws Exception {
        String lowConfidenceSession = completeSessionWithConfidences(
                List.of(new BigDecimal("4.0"), new BigDecimal("4.0"), new BigDecimal("4.0")),
                List.of(VERY_LOW_CONFIDENCE, VERY_LOW_CONFIDENCE, VERY_LOW_CONFIDENCE));

        String highConfidenceSession = completeSessionWithConfidences(
                List.of(new BigDecimal("4.0"), new BigDecimal("4.0"), new BigDecimal("4.0")),
                List.of(VERY_HIGH_CONFIDENCE, VERY_HIGH_CONFIDENCE, VERY_HIGH_CONFIDENCE));

        List<String> lowLevels = levelsOf(lowConfidenceSession);
        List<String> highLevels = levelsOf(highConfidenceSession);

        assertEquals(3, lowLevels.size());
        assertEquals(lowLevels, highLevels, "能力等级不得随 confidence 变化");
        // 等级来自会话消息的 capabilityLevel（Java L3 → Java 追问 L4 → MySQL L2），与 confidence 无关
        assertEquals(List.of("L2", "L4", "L2"), lowLevels,
                "等级应取消息中的 capabilityLevel，实际=" + lowLevels);
    }

    /**
     * F14-1：弱项聚合只看 score，不看 confidence。
     *
     * <p>做法：同一用户同一技能连续两场各 2 条低分。
     * 第一场 confidence 极低、第二场极高，两次聚合都应各累加 2 次低分
     * （lowScoreCount 2 → 4），说明低分判定与 confidence 无关。
     */
    @Test
    void confidenceDoesNotAffectWeakPointAggregation() throws Exception {
        // 第一场：confidence 极低，Java 两条 4 分 → 创建周期，lowCount=2
        completeSessionWithConfidences(
                List.of(new BigDecimal("4.0"), new BigDecimal("4.0"), new BigDecimal("8.0")),
                List.of(VERY_LOW_CONFIDENCE, VERY_LOW_CONFIDENCE, VERY_LOW_CONFIDENCE));

        List<WeakPoint> afterFirst = weakPointsOfCurrentUser();
        assertEquals(1, afterFirst.size(), "两场都只有 Java 形成周期");
        assertEquals(2, afterFirst.get(0).getLowScoreCount(),
                "低 confidence 的 4 分同样计入低分");

        // 第二场：confidence 极高，Java 两条 4 分 → 追加到同一周期，lowCount=4
        completeSessionWithConfidences(
                List.of(new BigDecimal("4.0"), new BigDecimal("4.0"), new BigDecimal("8.0")),
                List.of(VERY_HIGH_CONFIDENCE, VERY_HIGH_CONFIDENCE, VERY_HIGH_CONFIDENCE));

        List<WeakPoint> afterSecond = weakPointsOfCurrentUser();
        assertEquals(1, afterSecond.size(), "同一技能身份不得因 confidence 变化而分裂出新周期");
        assertEquals(4, afterSecond.get(0).getLowScoreCount(),
                "高 confidence 的 4 分同样计入低分，累计应为 4");
        assertEquals(0, afterSecond.get(0).getConsecutivePassCount(),
                "低分不增加连续通过计数，与 confidence 无关");
    }

    /**
     * F14-2：confidence 必须原样存储与返回，后端不得改写、不得用它做任何修正。
     */
    @Test
    void confidenceIsStoredVerbatim() throws Exception {
        BigDecimal oddConfidence = new BigDecimal("0.123");

        String sessionId = completeSessionWithConfidences(
                List.of(new BigDecimal("7.0"), new BigDecimal("7.0"), new BigDecimal("7.0")),
                List.of(oddConfidence, oddConfidence, oddConfidence));

        List<AnswerScore> scores = scoresOf(sessionId);
        assertEquals(3, scores.size());
        for (AnswerScore score : scores) {
            assertNotNull(score.getConfidence());
            assertEquals(0, oddConfidence.compareTo(score.getConfidence()),
                    "confidence 必须原样落库，实际=" + score.getConfidence());
        }
    }

    // ==================== 辅助方法 ====================

    /**
     * 走标准 3 轮面试（Java → Java → MySQL）并生成报告，confidence 逐条指定。
     */
    private String completeSessionWithConfidences(List<BigDecimal> scores, List<BigDecimal> confidences)
            throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        assertEquals(scores.size(), ids.size(), "ANALYSIS 消息数必须与评分条数一致");

        fakeChatModel.enqueueResponses(evaluationResponse(ids, scores, DIM_SCORES,
                List.of("原理深度不足"), null, confidences));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(2));
        return sessionId;
    }

    private void assertReportTotalScore(String sessionId, double expected) throws Exception {
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.totalScore").value(expected));
    }

    private List<AnswerScore> scoresOf(String sessionId) {
        return answerScoreMapper.selectList(new LambdaQueryWrapper<AnswerScore>()
                .eq(AnswerScore::getSessionId, Long.valueOf(sessionId))
                .orderByAsc(AnswerScore::getId));
    }

    private List<String> levelsOf(String sessionId) {
        return scoresOf(sessionId).stream().map(AnswerScore::getCapabilityLevel).toList();
    }

    private List<WeakPoint> weakPointsOfCurrentUser() {
        return weakPointMapper.selectList(new LambdaQueryWrapper<WeakPoint>()
                .eq(WeakPoint::getUserId, testUserId)
                .orderByAsc(WeakPoint::getId));
    }

}
