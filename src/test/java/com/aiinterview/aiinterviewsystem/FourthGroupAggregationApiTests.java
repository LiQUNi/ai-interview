package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 报告写入链路的技能身份与聚合状态集成测试（审计 F11-2）：
 * 走真实报告生成链路（Controller → Service → 事务模板 → MySQL），验证
 * 统一写入边界上的 skill_identity / aggregation_state / weak_point_id 语义。
 */
@Import(FourthGroupAggregationApiTests.OverlongAliasConfig.class)
class FourthGroupAggregationApiTests extends BaseFlowTest {

    /** 测试专用别名：把短技能映射到超长目标身份，用于端到端验证 EXCLUDED 路径。 */
    static final String OVERLONG_ALIAS_SKILL = "超长别名技能";

    @TestConfiguration
    static class OverlongAliasConfig {

        @Bean
        @Primary
        SkillNameNormalizer overlongAliasNormalizer() {
            return new SkillNameNormalizer(Map.of(
                    OVERLONG_ALIAS_SKILL, "x".repeat(300)));
        }

    }

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private InterviewMessageMapper customMessageMapper;

    private final AtomicLong messageIdSeq = new AtomicLong(8_000_000L);

    @Test
    void reportWritesIdentityAndAggregationState() throws Exception {
        String sessionId = completeSessionWithReport(
                new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("8.0"));

        List<AnswerScore> scores = scoresOf(sessionId);
        assertEquals(3, scores.size());

        List<AnswerScore> javaScores = scores.stream().filter(score -> "Java".equals(score.getSkill())).toList();
        assertEquals(2, javaScores.size());
        assertTrue(javaScores.stream().allMatch(score -> "java".equals(score.getSkillIdentity())));
        assertTrue(javaScores.stream().allMatch(score -> AnswerScore.AGGREGATION_ASSIGNED.equals(score.getAggregationState())),
                "形成周期的 Java 评分必须为 ASSIGNED");

        AnswerScore mysql = scores.stream().filter(score -> "MySQL".equals(score.getSkill())).findFirst().orElseThrow();
        assertEquals("mysql", mysql.getSkillIdentity());
        assertEquals(AnswerScore.AGGREGATION_PENDING, mysql.getAggregationState(),
                "单条高分未达创建条件，必须保持 PENDING");
        assertNull(mysql.getWeakPointId());

        List<WeakPoint> rows = weakPoints();
        assertEquals(1, rows.size());
        WeakPoint row = rows.get(0);
        assertEquals("java", row.getSkillIdentity());
        assertEquals(2, row.getLowScoreCount());
        assertEquals(2, answerScoreMapper.selectByWeakPointId(row.getId()).size(),
                "周期统计必须与实际归属评分集合一致");
    }

    @Test
    void overlongSkillIsExcludedButReportStillSucceeds() throws Exception {
        // 原始技能本身很短（可正常存入 interview_message.skill），
        // 但 alias 目标身份超长（300 > 255）→ 必须 EXCLUDED 且不截断
        Long sessionId = createCustomSession(OVERLONG_ALIAS_SKILL, List.of("5.0", "4.0"));

        generateReport(String.valueOf(sessionId), List.of(new BigDecimal("5.0"), new BigDecimal("4.0")));

        List<AnswerScore> scores = scoresOf(String.valueOf(sessionId));
        assertEquals(2, scores.size());
        for (AnswerScore score : scores) {
            assertEquals(OVERLONG_ALIAS_SKILL, score.getSkill(), "原始技能必须完整保留，不得截断");
            assertNull(score.getSkillIdentity(), "超长身份不得截断后写入");
            assertEquals(AnswerScore.AGGREGATION_EXCLUDED, score.getAggregationState(),
                    "无法聚合的评分必须标记 EXCLUDED");
            assertNull(score.getWeakPointId());
        }
        assertTrue(weakPoints().isEmpty(), "EXCLUDED 评分不得创建薄弱点");
    }

    @Test
    void legacyRowsAreFrozenWhenNewReportIsGenerated() throws Exception {
        // 历史评分（aggregation_state / skill_identity 为 NULL）
        AnswerScore legacyScore = new AnswerScore();
        legacyScore.setSessionId(createCustomSession("Java", List.of("4.0")));
        legacyScore.setUserId(testUserId);
        legacyScore.setMessageId(messageIdSeq.incrementAndGet());
        legacyScore.setSkill("Java");
        legacyScore.setCapabilityLevel("L2");
        legacyScore.setScore(new BigDecimal("4.0"));
        legacyScore.setConfidence(new BigDecimal("0.900"));
        legacyScore.setReasoning("历史评分");
        legacyScore.setCreateTime(LocalDateTime.now());
        answerScoreMapper.insert(legacyScore);

        // 历史 weak_point（skill_identity 为 NULL，计数故意与新周期不同）
        WeakPoint legacyWeakPoint = new WeakPoint();
        legacyWeakPoint.setUserId(testUserId);
        legacyWeakPoint.setSkill("Java");
        legacyWeakPoint.setWeaknessType("DEPTH");
        legacyWeakPoint.setDescription("历史薄弱点");
        legacyWeakPoint.setStatus(WeakPoint.STATUS_ACTIVE);
        legacyWeakPoint.setLowScoreCount(7);
        legacyWeakPoint.setHighScoreCount(3);
        legacyWeakPoint.setConsecutivePassCount(1);
        legacyWeakPoint.setLastScoreId(legacyScore.getId());
        legacyWeakPoint.setLastScoreValue(new BigDecimal("4.0"));
        legacyWeakPoint.setCreateTime(LocalDateTime.now());
        legacyWeakPoint.setUpdateTime(LocalDateTime.now());
        weakPointMapper.insert(legacyWeakPoint);

        // 新报告：Java 两次低分 → 必须新建周期，历史数据一律不动
        String sessionId = completeSessionWithReport(
                new BigDecimal("5.0"), new BigDecimal("4.0"), new BigDecimal("8.0"));

        List<WeakPoint> rows = weakPoints();
        assertEquals(2, rows.size(), "legacy 与新周期必须并存");

        WeakPoint legacyReloaded = weakPointMapper.selectById(legacyWeakPoint.getId());
        assertNull(legacyReloaded.getSkillIdentity());
        assertEquals(WeakPoint.STATUS_ACTIVE, legacyReloaded.getStatus());
        assertEquals(7, legacyReloaded.getLowScoreCount());
        assertEquals(3, legacyReloaded.getHighScoreCount());
        assertEquals(legacyScore.getId(), legacyReloaded.getLastScoreId());

        WeakPoint created = rows.stream()
                .filter(row -> !row.getId().equals(legacyWeakPoint.getId()))
                .findFirst().orElseThrow();
        assertEquals("java", created.getSkillIdentity());
        assertEquals(2, created.getLowScoreCount(), "新周期从零累计");

        AnswerScore legacyReloadedScore = answerScoreMapper.selectById(legacyScore.getId());
        assertNull(legacyReloadedScore.getSkillIdentity(), "历史评分不得被回填");
        assertNull(legacyReloadedScore.getAggregationState());
        assertNull(legacyReloadedScore.getWeakPointId());

        // 新报告本身的评分仍正确写入
        assertEquals(3, scoresOf(sessionId).size());
    }

    // ==================== 辅助方法 ====================

    private List<AnswerScore> scoresOf(String sessionId) {
        return answerScoreMapper.selectList(new LambdaQueryWrapper<AnswerScore>()
                .eq(AnswerScore::getSessionId, Long.valueOf(sessionId))
                .orderByAsc(AnswerScore::getId));
    }

    private List<WeakPoint> weakPoints() {
        return weakPointMapper.selectList(new LambdaQueryWrapper<WeakPoint>()
                .eq(WeakPoint::getUserId, testUserId)
                .orderByAsc(WeakPoint::getId));
    }

    /**
     * 创建一场已结束的自定义会话（每轮 QUESTION/ANSWER/ANALYSIS 三元组），返回会话ID。
     */
    private Long createCustomSession(String skill, List<String> roundScores) {
        LocalDateTime now = LocalDateTime.now();
        InterviewSession session = new InterviewSession();
        session.setUserId(testUserId);
        session.setJobDescriptionVersionId(jdVersionId);
        session.setResumeId(resumeId);
        session.setStatus("END");
        session.setEndTime(now);
        session.setCreateTime(now);
        session.setUpdateTime(now);
        interviewSessionMapper.insert(session);

        for (int round = 1; round <= roundScores.size(); round++) {
            InterviewMessage question = new InterviewMessage();
            question.setSessionId(session.getId());
            question.setRole("AI");
            question.setMessageType("QUESTION");
            question.setSkill(skill);
            question.setLevel("L2");
            question.setContent("第" + round + "题：" + skill);
            question.setStructuredData("{\"currentSkill\":\"" + skill + "\",\"capabilityLevel\":\"L2\",\"questionType\":\"PROJECT\"}");
            question.setCreateTime(now.plusMinutes(round));
            customMessageMapper.insert(question);

            InterviewMessage answer = new InterviewMessage();
            answer.setSessionId(session.getId());
            answer.setRole("USER");
            answer.setMessageType("ANSWER");
            answer.setContent("第" + round + "轮回答");
            answer.setCreateTime(now.plusMinutes(round).plusSeconds(1));
            customMessageMapper.insert(answer);

            InterviewMessage analysis = new InterviewMessage();
            analysis.setSessionId(session.getId());
            analysis.setRole("AI");
            analysis.setMessageType("ANALYSIS");
            analysis.setSkill(skill);
            analysis.setLevel("L2");
            analysis.setContent("第" + round + "轮分析");
            analysis.setStructuredData("{\"currentSkill\":\"" + skill
                    + "\",\"capabilityLevel\":\"L2\",\"answerSummary\":\"摘要\",\"evidence\":[],"
                    + "\"evidenceSufficiency\":\"SUFFICIENT\",\"strengths\":[],\"gaps\":[],"
                    + "\"suggestedNextAction\":\"END\",\"followUpDirection\":null,"
                    + "\"nextSkill\":null,\"nextLevel\":null}");
            analysis.setCreateTime(now.plusMinutes(round).plusSeconds(2));
            customMessageMapper.insert(analysis);
        }
        return session.getId();
    }

    private void generateReport(String sessionId, List<BigDecimal> scores) throws Exception {
        List<Long> ids = customMessageMapper.selectList(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                                .eq(InterviewMessage::getMessageType, "ANALYSIS")
                                .orderByAsc(InterviewMessage::getId))
                .stream().map(InterviewMessage::getId).toList();
        assertNotNull(ids);
        assertEquals(scores.size(), ids.size());

        fakeChatModel.enqueueResponses(evaluationResponse(ids, scores, List.of(
                new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
                new BigDecimal("6.0"), new BigDecimal("6.0"))));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(2));
    }

}
