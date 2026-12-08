package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnswerAnalysisResult;
import com.aiinterview.aiinterviewsystem.service.interview.DefaultInterviewEndRule;
import com.aiinterview.aiinterviewsystem.service.interview.EndRuleContext;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewDecision;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewDecisionMaker;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewEndRule;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewStatus;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpAssessment;
import com.aiinterview.aiinterviewsystem.service.interview.skill.Importance;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * InterviewDecisionMaker 决策规则单元测试（U 层，不启动 Spring、不调用模型、不连数据库）。
 *
 * <p>覆盖两组规则：
 * <ul>
 *   <li>第一组（T-16～T-25、T-33、T-44、20 次硬上限）：后端统一裁决结束与切换，
 *       AI 的 END / SWITCH / FOLLOW_UP 都不能绕过"最少 3 次有效回答 + high 技能全部覆盖"与 20 次硬上限；</li>
 *   <li>第二组（审计 F-01 / R5 / R8）：追问治理只影响"追问还是切换"，
 *       <b>不产生 END</b>；治理触发时按治理器给定的技能切换；无可用技能时受控失败。</li>
 * </ul>
 */
class InterviewDecisionMakerTests {

    private static final SkillNameNormalizer NORMALIZER = new SkillNameNormalizer();

    /** JD：Java(高)、MySQL(中)、Redis(低) —— high 集合 = {Java} */
    private static final List<JdSkillView> JD_JAVA_HIGH = List.of(
            new JdSkillView("Java", "java", Importance.HIGH, false, 0),
            new JdSkillView("MySQL", "mysql", Importance.MEDIUM, false, 1),
            new JdSkillView("Redis", "redis", Importance.LOW, false, 2));

    /** JD：Spring Boot(高)、MySQL(高)、Redis(低) —— high 集合 = {Spring Boot, MySQL} */
    private static final List<JdSkillView> JD_TWO_HIGH = List.of(
            new JdSkillView("Spring Boot", "spring boot", Importance.HIGH, false, 0),
            new JdSkillView("MySQL", "mysql", Importance.HIGH, false, 1),
            new JdSkillView("Redis", "redis", Importance.LOW, false, 2));

    private final InterviewDecisionMaker decisionMaker =
            new InterviewDecisionMaker(new DefaultInterviewEndRule(), NORMALIZER);

    /**
     * 默认治理裁决：追问额度可用（既有第一组用例的语义前提）。
     */
    private InterviewDecision decide(AnswerAnalysisResult analysis, List<JdSkillView> jdSkills,
                                     EndRuleContext context) {
        return decisionMaker.decide(analysis, jdSkills, context, FollowUpAssessment.allow());
    }

    private AnswerAnalysisResult analysis(String action, String nextSkill, String direction, String level) {
        AnswerAnalysisResult result = new AnswerAnalysisResult();
        result.setCurrentSkill("Java");
        result.setCapabilityLevel(level);
        result.setAnswerSummary("回答摘要");
        result.setEvidence(List.of());
        result.setEvidenceSufficiency("INSUFFICIENT");
        result.setStrengths(List.of());
        result.setGaps(List.of("缺口"));
        result.setSuggestedNextAction(action);
        result.setFollowUpDirection(direction);
        result.setNextSkill(nextSkill);
        result.setNextLevel(level);
        return result;
    }

    private EndRuleContext context(int validAnswers, int persistedAnswers,
                                   List<String> covered, List<String> uncovered,
                                   String currentSkill, String aiAction) {
        return new EndRuleContext(
                InterviewStatus.WAIT_ANSWER,
                validAnswers,
                persistedAnswers,
                Stream.concat(covered.stream(), uncovered.stream()).toList(),
                covered,
                uncovered,
                currentSkill,
                aiAction);
    }

    // ==================== 最少回答次数（T-16 / T-17 / T-22） ====================

    @Test
    void t16_oneValidAnswerAiSuggestsEnd_forcesFollowUp() {
        InterviewDecision decision = decide(
                analysis("END", null, "未达最低轮数", "L2"),
                JD_JAVA_HIGH,
                context(1, 1, List.of("Java"), List.of(), "Java", "END"));

        assertEquals(InterviewStatus.FOLLOW_UP, decision.nextStatus());
        assertEquals("未达最低轮数", decision.followUpDirection());
    }

    @Test
    void t17_twoValidAnswersWithFullCoverageAiSuggestsEnd_forcesFollowUp() {
        InterviewDecision decision = decide(
                analysis("END", null, null, "L2"),
                JD_JAVA_HIGH,
                context(2, 2, List.of("Java"), List.of(), "Java", "END"));

        assertEquals(InterviewStatus.FOLLOW_UP, decision.nextStatus(), "2 次有效回答不得结束");
    }

    @Test
    void t22_twoValidAnswersCoverageCompleteAiSuggestsEnd_forcesFollowUp() {
        InterviewDecision decision = decide(
                analysis("END", null, "继续追问", "L2"),
                JD_TWO_HIGH,
                context(2, 2, List.of("Spring Boot", "MySQL"), List.of(), "MySQL", "END"));

        assertEquals(InterviewStatus.FOLLOW_UP, decision.nextStatus());
    }

    // ==================== 覆盖完成 + 3 次有效回答 → 强制结束（T-18 / T-20 / T-24 / T-25） ====================

    @Test
    void t18_threeValidAnswersCoverageCompleteAiSuggestsFollowUp_forcesEnd() {
        InterviewDecision decision = decide(
                analysis("FOLLOW_UP", null, "继续深挖", "L3"),
                JD_JAVA_HIGH,
                context(3, 3, List.of("Java"), List.of(), "Java", "FOLLOW_UP"));

        assertEquals(InterviewStatus.END, decision.nextStatus(), "覆盖完成后 AI 的 FOLLOW_UP 不得延长面试");
        assertNull(decision.nextSkill());
    }

    @Test
    void t20_threeValidAnswersCoverageCompleteAiSuggestsSwitch_forcesEnd() {
        InterviewDecision decision = decide(
                analysis("SWITCH", "MySQL", null, "L2"),
                JD_JAVA_HIGH,
                context(3, 3, List.of("Java"), List.of(), "Java", "SWITCH"));

        assertEquals(InterviewStatus.END, decision.nextStatus(), "AI 不得通过 SWITCH 绕过强制结束");
        assertNull(decision.nextSkill());
    }

    @Test
    void t24_emptyHighSkillSetThreeValidAnswersAiSuggestsFollowUp_forcesEnd() {
        List<JdSkillView> noHigh = List.of(
                new JdSkillView("MySQL", "mysql", Importance.MEDIUM, false, 0));
        InterviewDecision decision = decide(
                analysis("FOLLOW_UP", null, "继续", "L2"),
                noHigh,
                context(3, 3, List.of("MySQL"), List.of(), "MySQL", "FOLLOW_UP"));

        assertEquals(InterviewStatus.END, decision.nextStatus(), "high 集合为空时 3 次有效回答即可结束");
    }

    @Test
    void t25_lastHighSkillCoveredOnThirdRound_forcesEnd() {
        InterviewDecision decision = decide(
                analysis("FOLLOW_UP", null, "继续", "L3"),
                JD_TWO_HIGH,
                context(3, 3, List.of("Spring Boot", "MySQL"), List.of(), "MySQL", "FOLLOW_UP"));

        assertEquals(InterviewStatus.END, decision.nextStatus());
    }

    // ==================== 覆盖不完整时不得结束（T-19） ====================

    @Test
    void t19_threeValidAnswersWithUncoveredHigh_aiSuggestsEnd_fallsBackToFollowUp() {
        InterviewDecision decision = decide(
                analysis("END", null, "继续追问当前技能", "L2"),
                JD_TWO_HIGH,
                context(3, 3, List.of("Spring Boot"), List.of("MySQL"), "Spring Boot", "END"));

        assertEquals(InterviewStatus.FOLLOW_UP, decision.nextStatus(), "覆盖不完整时 AI 的 END 不得生效");
        assertEquals("继续追问当前技能", decision.followUpDirection());
    }

    // ==================== 20 次硬上限 ====================

    @Test
    void answeredCountAtLimit_forcesEndWithoutConsultingEndRule() {
        boolean[] endRuleInvoked = {false};
        InterviewEndRule spyRule = ctx -> {
            endRuleInvoked[0] = true;
            return false;
        };
        InterviewDecisionMaker maker = new InterviewDecisionMaker(spyRule, NORMALIZER);

        InterviewDecision decision = maker.decide(
                analysis("FOLLOW_UP", null, "继续追问", "L2"),
                JD_TWO_HIGH,
                context(InterviewDecisionMaker.MAX_ANSWERED_ROUNDS, InterviewDecisionMaker.MAX_ANSWERED_ROUNDS,
                        List.of("Spring Boot"), List.of("MySQL"), "Spring Boot", "FOLLOW_UP"),
                FollowUpAssessment.allow());

        assertEquals(InterviewStatus.END, decision.nextStatus(), "达到上限必须结束，即使覆盖不完整");
        assertFalse(endRuleInvoked[0], "达到硬上限时不应再咨询结束规则");
    }

    @Test
    void answeredCountJustBelowLimit_stillFollowsAiSuggestion() {
        InterviewDecision decision = decide(
                analysis("FOLLOW_UP", null, "继续追问", "L2"),
                JD_TWO_HIGH,
                context(InterviewDecisionMaker.MAX_ANSWERED_ROUNDS - 1, InterviewDecisionMaker.MAX_ANSWERED_ROUNDS - 1,
                        List.of("Spring Boot"), List.of("MySQL"), "Spring Boot", "FOLLOW_UP"));

        assertEquals(InterviewStatus.FOLLOW_UP, decision.nextStatus());
        assertEquals("继续追问", decision.followUpDirection());
    }

    // ==================== SWITCH 目标解析（T-33 / T-44） ====================

    @Test
    void switchToValidUncoveredSkill_acceptsSkillAndSuggestedLevel() {
        InterviewDecision decision = decide(
                analysis("SWITCH", "MySQL", null, "L2"),
                JD_JAVA_HIGH,
                context(1, 1, List.of("Java"), List.of(), "Java", "SWITCH"));

        assertEquals(InterviewStatus.SWITCH, decision.nextStatus());
        assertEquals("MySQL", decision.nextSkill());
        assertEquals("L2", decision.nextLevel());
    }

    @Test
    void t33_switchToAlreadyCoveredSkill_neverSwitchesBackToIt() {
        InterviewDecision decision = decide(
                analysis("SWITCH", "MySQL", null, "L2"),
                JD_JAVA_HIGH,
                context(2, 2, List.of("Java", "MySQL"), List.of(), "MySQL", "SWITCH"));

        assertEquals(InterviewStatus.SWITCH, decision.nextStatus());
        assertEquals("Redis", decision.nextSkill(),
                "AI 建议切回已覆盖的 MySQL 时必须拒绝，改为 JD 中下一个未覆盖技能");
        assertFalse("MySQL".equals(decision.nextSkill()));
    }

    @Test
    void t44_switchToSkillOutsideJd_fallsBackToNextUncoveredSkillByImportance() {
        InterviewDecision decision = decide(
                analysis("SWITCH", "Kubernetes", null, "L2"),
                JD_JAVA_HIGH,
                context(1, 1, List.of("Java"), List.of(), "Java", "SWITCH"));

        assertEquals(InterviewStatus.SWITCH, decision.nextStatus());
        assertEquals("MySQL", decision.nextSkill(), "越界技能必须回退到 JD 中下一个未覆盖技能");
    }

    @Test
    void t44_switchWhenNoSkillAvailable_fallsBackToFollowUp() {
        InterviewDecision decision = decide(
                analysis("SWITCH", null, "全部已覆盖", "L2"),
                JD_JAVA_HIGH,
                context(1, 1, List.of("Java", "MySQL", "Redis"), List.of(), "Redis", "SWITCH"));

        assertEquals(InterviewStatus.FOLLOW_UP, decision.nextStatus());
        assertEquals("全部已覆盖", decision.followUpDirection());
    }

    @Test
    void t44_switchTargetComparedBySkillIdentity() {
        // 大小写/空白差异属于同一技能身份，不得被当作"未覆盖的新技能"
        InterviewDecision decision = decide(
                analysis("SWITCH", "  mysql ", null, "L2"),
                JD_JAVA_HIGH,
                context(2, 2, List.of("Java", "MySQL"), List.of(), "Java", "SWITCH"));

        assertFalse("MySQL".equals(decision.nextSkill()), "同一技能身份的变体不得被重复切换");
        assertEquals("Redis", decision.nextSkill());
    }

    // ==================== 非法 / 缺失动作回退 ====================

    @Test
    void unknownOrBlankAction_fallsBackToFollowUp() {
        for (String action : List.of("STOP", "SWITCH结束", "")) {
            InterviewDecision decision = decide(
                    analysis(action, null, "兜底方向", "L3"),
                    JD_JAVA_HIGH,
                    context(2, 2, List.of("Java"), List.of(), "Java", action));

            assertEquals(InterviewStatus.FOLLOW_UP, decision.nextStatus(), "非法动作应回退追问：" + action);
            assertEquals("兜底方向", decision.followUpDirection());
        }
    }

    @Test
    void nullAction_fallsBackToFollowUp() {
        InterviewDecision decision = decide(
                analysis(null, null, "兜底方向", "L2"),
                JD_JAVA_HIGH,
                context(2, 2, List.of("Java"), List.of(), "Java", null));

        assertEquals(InterviewStatus.FOLLOW_UP, decision.nextStatus());
    }

    @Test
    void maxAnsweredRoundsConstantIsTwenty() {
        assertTrue(InterviewDecisionMaker.MAX_ANSWERED_ROUNDS == 20);
    }

    // ==================== 第二组：追问治理（R5 / R8） ====================

    @Test
    void followUpGovernance_consecutiveLimitForcesSwitch() {
        // AI 仍建议追问，但治理器判定连续追问已达上限 → 必须切换，且不得结束
        InterviewDecision decision = decisionMaker.decide(
                analysis("FOLLOW_UP", null, "继续深挖", "L3"),
                JD_TWO_HIGH,
                context(2, 2, List.of("Spring Boot"), List.of("MySQL"), "Spring Boot", "FOLLOW_UP"),
                FollowUpAssessment.switchTo("MySQL", "同一技能连续问题已达上限（3 道）"));

        assertEquals(InterviewStatus.SWITCH, decision.nextStatus());
        assertEquals("MySQL", decision.nextSkill());
    }

    @Test
    void followUpGovernance_neverProducesEndWhenQuotaExhausted() {
        // 追问额度耗尽不是结束条件：未满足第一组结束规则时必须继续面试
        InterviewDecision decision = decisionMaker.decide(
                analysis("FOLLOW_UP", null, "继续深挖", "L3"),
                JD_TWO_HIGH,
                context(2, 2, List.of("Spring Boot"), List.of("MySQL"), "Spring Boot", "FOLLOW_UP"),
                FollowUpAssessment.switchTo("MySQL", "同一技能累计追问已达上限（3 次）"));

        assertFalse(decision.nextStatus() == InterviewStatus.END,
                "追问治理不得把面试提前结束");
    }

    @Test
    void followUpGovernance_endRuleStillWins() {
        // 已满足"3 次有效回答 + high 全覆盖"时，结束优先于追问治理
        InterviewDecision decision = decisionMaker.decide(
                analysis("FOLLOW_UP", null, "继续深挖", "L3"),
                JD_TWO_HIGH,
                context(3, 3, List.of("Spring Boot", "MySQL"), List.of(), "MySQL", "FOLLOW_UP"),
                FollowUpAssessment.switchTo("Redis", "同一技能连续问题已达上限（3 道）"));

        assertEquals(InterviewStatus.END, decision.nextStatus());
    }

    @Test
    void followUpGovernance_noViableSkill_throwsBusinessValidation() {
        // 追问不可用且没有可切换技能：受控失败，不得伪造结束，也不得无限追问
        AiServiceException exception = assertThrows(AiServiceException.class, () -> decisionMaker.decide(
                analysis("FOLLOW_UP", null, "继续深挖", "L3"),
                JD_TWO_HIGH,
                context(2, 2, List.of("Spring Boot", "MySQL"), List.of(), "Spring Boot", "FOLLOW_UP"),
                FollowUpAssessment.noViableOption("全部技能追问额度已用尽")));

        assertTrue(exception.getMessage().contains("无法继续生成有效问题"),
                "message=" + exception.getMessage());
    }

    @Test
    void followUpGovernance_aiSwitchStillTakesPrecedenceOverGovernance() {
        // AI 建议的合法切换目标优先于治理器兜底（治理只在追问不可用时兜底）
        InterviewDecision decision = decisionMaker.decide(
                analysis("SWITCH", "Redis", null, "L2"),
                JD_JAVA_HIGH,
                context(2, 2, List.of("Java", "MySQL"), List.of(), "Java", "SWITCH"),
                FollowUpAssessment.switchTo("MySQL", "同一技能连续问题已达上限（3 道）"));

        assertEquals(InterviewStatus.SWITCH, decision.nextStatus());
        assertEquals("Redis", decision.nextSkill(), "AI 的合法切换目标应被采纳");
    }

}
