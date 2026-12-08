package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.service.interview.followup.DuplicateVerdict;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpAssessment;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpGovernor;
import com.aiinterview.aiinterviewsystem.service.interview.followup.QuestionHistory;
import com.aiinterview.aiinterviewsystem.service.interview.skill.Importance;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 追问治理器单元测试（U 层，纯逻辑：不启动 Spring、不连数据库、不调用模型）。
 *
 * <p>覆盖审计 F-01 的治理规则：
 * <ul>
 *   <li>R1 同一技能最多连续 3 道问题（初始 1 + 追问 2）；</li>
 *   <li>R2 同一技能累计最多 3 次追问，切换离开再回来不重置；</li>
 *   <li>R3 问题重复检测（确定性重复 / 高相似度疑似重复 / 技术标识不同不算重复）；</li>
 *   <li>R4 追问方向去重；</li>
 *   <li>R5 技能切换优先级与"没有可用技能"的受控结果。</li>
 * </ul>
 */
class FollowUpGovernorTests {

    private static final SkillNameNormalizer NORMALIZER = new SkillNameNormalizer();

    private final FollowUpGovernor governor = new FollowUpGovernor(NORMALIZER, new JsonMapper());

    /** JD：Spring Boot(高)、MySQL(高)、Redis(低) */
    private static final List<JdSkillView> JD = List.of(
            new JdSkillView("Spring Boot", "spring boot", Importance.HIGH, false, 0),
            new JdSkillView("MySQL", "mysql", Importance.HIGH, false, 1),
            new JdSkillView("Redis", "redis", Importance.LOW, false, 2));

    // ==================== 构造工具 ====================

    private InterviewMessage question(String skill, String text) {
        InterviewMessage message = new InterviewMessage();
        message.setMessageType("QUESTION");
        message.setRole("AI");
        message.setSkill(skill);
        message.setLevel("L3");
        message.setContent(text);
        return message;
    }

    private InterviewMessage answer(String text) {
        InterviewMessage message = new InterviewMessage();
        message.setMessageType("ANSWER");
        message.setRole("USER");
        message.setContent(text);
        return message;
    }

    private InterviewMessage analysis(String skill, String action, String direction) {
        InterviewMessage message = new InterviewMessage();
        message.setMessageType("ANALYSIS");
        message.setRole("AI");
        message.setSkill(skill);
        message.setLevel("L2");
        message.setContent("回答摘要");
        message.setStructuredData("{\"currentSkill\":\"" + skill + "\",\"suggestedNextAction\":\""
                + action + "\",\"followUpDirection\":"
                + (direction == null ? "null" : "\"" + direction + "\"") + "}");
        return message;
    }

    /**
     * 构造 n 道同一技能的问题（每题都配一个 ANSWER 与 ANALYSIS，模拟真实持久化序列）。
     */
    private List<InterviewMessage> rounds(String skill, int count) {
        List<InterviewMessage> messages = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            messages.add(question(skill, skill + " 问题 " + i));
            messages.add(answer("回答 " + i));
            messages.add(analysis(skill, "FOLLOW_UP", "方向 " + i));
        }
        return messages;
    }

    // ==================== 历史重建口径 ====================

    @Test
    void historyCountsConsecutiveAndCumulativeFollowUps() {
        QuestionHistory history = governor.historyOf(rounds("Spring Boot", 3));

        assertEquals(3, history.consecutiveCount("spring boot"));
        assertEquals(3, history.questionCount("spring boot"));
        assertEquals(2, history.confirmedFollowUpCount("spring boot"), "3 道题 = 1 道初始 + 2 次追问");
        assertEquals(0, history.unknownFollowUpCount("spring boot"));
        assertEquals(2, history.followUpCount("spring boot"), "3 道题 = 1 道初始 + 2 次追问");
        assertEquals(4, history.nextQuestionIndex(), "已问 3 道，下一道是第 4 道");
    }

    // ==================== T1：切换离开再切回来不计入 FOLLOW_UP ====================

    @Test
    void t1_switchBackQuestionIsNotCountedAsFollowUp() {
        // Java 初始 → Java 追问 → MySQL 切换 → Java 切回 → Java 追问
        List<InterviewMessage> messages = new ArrayList<>();
        messages.addAll(rounds("Java", 2));
        messages.addAll(rounds("MySQL", 1));
        messages.add(question("Java", "Java 问题 4（切换回来）"));
        messages.add(answer("回答"));
        messages.add(analysis("Java", "FOLLOW_UP", "方向 4"));
        messages.add(question("Java", "Java 问题 5（真正的追问）"));

        QuestionHistory history = governor.historyOf(messages);

        assertEquals(4, history.questionCount("java"), "Java 一共 4 道题");
        assertEquals(2, history.confirmedFollowUpCount("java"),
                "只有第 2 道和第 5 道是追问；第 4 道是 SWITCH 回来，不计入");
        assertEquals(0, history.unknownFollowUpCount("java"));
        assertEquals(2, history.followUpCount("java"), "累计额度消耗 = 2，不是问题数 - 1 = 3");
    }

    @Test
    void historyDoesNotResetCumulativeCountAfterSwitch() {
        // Spring Boot ×2 → MySQL ×1 → 回到 Spring Boot ×1（切回，不是追问）
        List<InterviewMessage> messages = new ArrayList<>();
        messages.addAll(rounds("Spring Boot", 2));
        messages.addAll(rounds("MySQL", 1));
        messages.add(question("Spring Boot", "Spring Boot 问题 3"));
        QuestionHistory history = governor.historyOf(messages);

        assertEquals(1, history.consecutiveCount("spring boot"), "连续计数按尾部重新计算");
        assertEquals(3, history.questionCount("spring boot"));
        assertEquals(1, history.confirmedFollowUpCount("spring boot"),
                "切回来那道是 SWITCH，不算追问；累计值 = 1");
    }

    @Test
    void historyCollectsOnlyUsedFollowUpDirections() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("MySQL", "MySQL 索引"));
        messages.add(answer("回答"));
        // AI 建议 SWITCH：这条分析的方向不构成"已使用"
        messages.add(analysis("MySQL", "SWITCH", null));
        messages.add(question("MySQL", "MySQL 事务"));
        messages.add(answer("回答"));
        messages.add(analysis("MySQL", "FOLLOW_UP", "追问事务隔离级别"));
        // 只有真正落库的 FOLLOW_UP 题目才消耗方向
        messages.add(question("MySQL", "MySQL 事务隔离级别"));

        QuestionHistory history = governor.historyOf(messages);

        assertEquals(List.of("追问事务隔离级别"), history.directionsOf("mysql"),
                "方向只来自实际落库的 FOLLOW_UP 题目所配对的分析记录");
    }

    // ==================== T2：旧记录（缺 producedBy）邻接重建 ====================

    @Test
    void t2_legacyQuestionsAreReconstructedByAdjacency() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "Java 问题 1"));
        messages.add(question("Java", "Java 问题 2"));
        messages.add(question("MySQL", "MySQL 问题 1"));
        messages.add(question("MySQL", "MySQL 问题 2"));

        QuestionHistory history = governor.historyOf(messages);

        assertEquals(QuestionHistory.PRODUCED_BY_INITIAL, history.questions().get(0).producedBy());
        assertEquals(QuestionHistory.PRODUCED_BY_FOLLOW_UP, history.questions().get(1).producedBy(),
                "相邻技能相同 → FOLLOW_UP");
        assertEquals(QuestionHistory.PRODUCED_BY_SWITCH, history.questions().get(2).producedBy(),
                "相邻技能不同 → SWITCH");
        assertEquals(QuestionHistory.PRODUCED_BY_FOLLOW_UP, history.questions().get(3).producedBy());
        assertEquals(1, history.confirmedFollowUpCount("java"));
        assertEquals(1, history.confirmedFollowUpCount("mysql"));
    }

    @Test
    void t2_legacyChainIsNotInferredAcrossMissingSkill() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "Java 问题 1"));
        messages.add(question("Java", "Java 问题 2"));
        // 技能缺失的题目：无法归属任何技能，且打断邻接链
        InterviewMessage brokenSkill = question("Java", "技能缺失的问题");
        brokenSkill.setSkill(null);
        messages.add(brokenSkill);
        messages.add(question("Java", "Java 问题 4"));

        QuestionHistory history = governor.historyOf(messages);

        assertEquals(QuestionHistory.PRODUCED_BY_UNKNOWN, history.questions().get(3).producedBy(),
                "不得跨越技能缺失的记录推断");
        assertEquals(1, history.confirmedFollowUpCount("java"));
        assertEquals(1, history.unknownFollowUpCount("java"));
        assertEquals(2, history.followUpCount("java"), "未知记录保守消耗 1 次额度");
    }

    // ==================== T3：UNKNOWN 保守消耗额度且不进入方向历史 ====================

    @Test
    void t3_unknownRecordConsumesQuotaButNoDirection() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "Java 问题 1"));
        messages.add(answer("回答"));
        messages.add(analysis("Java", "FOLLOW_UP", "方向 1"));
        messages.add(question("Java", "Java 问题 2"));
        // 链断裂：技能缺失的题目
        InterviewMessage brokenSkill = question("Java", "技能缺失的问题");
        brokenSkill.setSkill(null);
        messages.add(brokenSkill);
        // 其后一题的上一道题技能身份缺失 → UNKNOWN，即使前面有带方向的分析
        messages.add(answer("回答"));
        messages.add(analysis("Java", "FOLLOW_UP", "方向 3"));
        messages.add(question("Java", "Java 问题 4"));

        QuestionHistory history = governor.historyOf(messages);

        assertEquals(1, history.confirmedFollowUpCount("java"));
        assertEquals(1, history.unknownFollowUpCount("java"));
        assertEquals(2, history.followUpCount("java"), "confirmed + unknown");
        assertEquals(List.of("方向 1"), history.directionsOf("java"),
                "UNKNOWN 记录不得消耗任何具体方向");
    }

    // ==================== T4：AI 建议 FOLLOW_UP 但后端最终 SWITCH ====================

    @Test
    void t4_aiSuggestedFollowUpButSwitchedDoesNotConsumeDirection() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "Java 问题 1"));
        messages.add(answer("回答"));
        // AI 建议 FOLLOW_UP 并给了方向，但后端最终切换到 MySQL
        messages.add(analysis("Java", "FOLLOW_UP", "追问 Java 并发细节"));
        messages.add(question("MySQL", "MySQL 问题 1"));

        QuestionHistory history = governor.historyOf(messages);

        assertEquals(QuestionHistory.PRODUCED_BY_SWITCH, history.questions().get(1).producedBy());
        assertTrue(history.directionsOf("java").isEmpty(),
                "AI 建议但未执行的方向不得消耗额度：" + history.directionsOf("java"));
        assertEquals(0, history.followUpCount("java"));
    }

    @Test
    void historySkipsUnparsableStructuredData() {
        InterviewMessage broken = analysis("MySQL", "FOLLOW_UP", "方向");
        broken.setStructuredData("{不是合法JSON");
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("MySQL", "MySQL 索引"));
        messages.add(broken);

        QuestionHistory history = governor.historyOf(messages);

        assertEquals(1, history.questionCount("mysql"), "脏数据不得让历史重建失败");
        assertTrue(history.directionsOf("mysql").isEmpty());
    }

    // ==================== R1：连续追问上限 ====================

    @Test
    void r1_followUpAllowedForInitialAndTwoFollowUps() {
        assertTrue(governor.assess("Spring Boot", null, governor.historyOf(rounds("Spring Boot", 1)),
                JD, List.of("Spring Boot")).followUpAllowed(), "第 1 道题后允许追问");
        assertTrue(governor.assess("Spring Boot", null, governor.historyOf(rounds("Spring Boot", 2)),
                JD, List.of("Spring Boot")).followUpAllowed(), "第 2 道题后允许追问");
    }

    @Test
    void r1_followUpBlockedAfterThreeConsecutiveQuestions() {
        FollowUpAssessment assessment = governor.assess("Spring Boot", null,
                governor.historyOf(rounds("Spring Boot", 3)), JD, List.of("Spring Boot"));

        assertFalse(assessment.followUpAllowed(), "连续 3 道后不得再追问");
        assertEquals("MySQL", assessment.nextSkill(), "必须切换到未覆盖的高重要度技能");
    }

    @Test
    void r1_switchToOtherSkillResetsConsecutiveCount() {
        List<InterviewMessage> messages = new ArrayList<>(rounds("Spring Boot", 3));
        messages.addAll(rounds("MySQL", 1));

        FollowUpAssessment assessment = governor.assess("MySQL", null,
                governor.historyOf(messages), JD, List.of("Spring Boot", "MySQL"));

        assertTrue(assessment.followUpAllowed(), "切换后新技能的连续计数从 1 开始");
    }

    // ==================== R2：累计追问上限 ====================

    @Test
    void r2_cumulativeLimitBlocksFollowUpEvenAfterSwitchBack() {
        // Spring Boot：初始 + 追问 + 追问（2 次）→ MySQL 切换 → Spring Boot 切回（SWITCH）
        // → Spring Boot 追问（第 3 次）→ 此时累计 3 次，必须拦下下一次追问
        List<InterviewMessage> messages = new ArrayList<>(rounds("Spring Boot", 3));
        messages.addAll(rounds("MySQL", 1));
        messages.add(question("Spring Boot", "Spring Boot 问题 4（切回）"));
        messages.add(question("Spring Boot", "Spring Boot 问题 5（第 3 次追问）"));

        QuestionHistory history = governor.historyOf(messages);
        assertEquals(3, history.confirmedFollowUpCount("spring boot"),
                "切回那道不算追问，累计应为 3 次");
        assertEquals(3, history.followUpCount("spring boot"));

        FollowUpAssessment assessment = governor.assess("Spring Boot", null, history,
                JD, List.of("Spring Boot", "MySQL"));

        assertFalse(assessment.followUpAllowed(), "累计 3 次追问后不得再追问");
        assertEquals(2, history.consecutiveCount("spring boot"),
                "尾部连续只有 2 道，本用例拦下追问的是 R2 而不是 R1");
    }

    // ==================== R4：追问方向去重 ====================

    @Test
    void r4_duplicateDirectionBlocksFollowUp() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("MySQL", "MySQL 索引"));
        messages.add(answer("回答"));
        messages.add(analysis("MySQL", "FOLLOW_UP", "追问索引失效的场景"));
        // 方向只有在对应的 FOLLOW_UP 题目真正落库后才算"已使用"
        messages.add(question("MySQL", "MySQL 索引失效的典型场景"));

        FollowUpAssessment assessment = governor.assess("MySQL", "  追问索引失效的场景  ",
                governor.historyOf(messages), JD, List.of());

        assertFalse(assessment.followUpAllowed(), "规范化后相同的方向视为重复");
    }

    @Test
    void r4_newDirectionStillAllowed() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("MySQL", "MySQL 索引"));
        messages.add(answer("回答"));
        messages.add(analysis("MySQL", "FOLLOW_UP", "追问索引失效的场景"));
        messages.add(question("MySQL", "MySQL 索引失效的典型场景"));

        FollowUpAssessment assessment = governor.assess("MySQL", "追问事务隔离级别与 MVCC",
                governor.historyOf(messages), JD, List.of());

        assertTrue(assessment.followUpAllowed());
    }

    // ==================== R3：问题重复检测 ====================

    private QuestionHistory historyOfQuestion(String skill, String text) {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question(skill, text));
        return governor.historyOf(messages);
    }

    @Test
    void r3_exactDuplicateDetectedIgnoringWhitespaceCaseAndPunctuation() {
        QuestionHistory history = historyOfQuestion("Java", "请说明 Java 线程池的核心参数？");

        DuplicateVerdict verdict = governor.checkQuestionText(
                "  请说明   java 线程池的核心参数  ", "Java", history);

        assertTrue(verdict.duplicate(), "空白、大小写、标点差异不得绕过确定性重复检测");
        assertEquals("EXACT", verdict.kind());
    }

    @Test
    void r3_exactDuplicateIsScopedToSameSkill() {
        // R3：完全重复与相似重复都只在同一技能身份内判断。
        // 历史里 Java 已经问过这道题，同一段文字换到 MySQL 下不构成重复——
        // 各技能考察点不同，跨技能拦截会让"切换技能"这个治理动作失去意义。
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "请说明 Java 线程池的核心参数"));
        messages.add(question("MySQL", "MySQL 索引失效的常见场景有哪些"));
        QuestionHistory history = governor.historyOf(messages);

        assertFalse(governor.checkQuestionText("请说明 Java 线程池的核心参数", "MySQL", history).duplicate(),
                "不同技能下的同名题面不得被跨技能拦截");
        assertTrue(governor.checkQuestionText("请说明 Java 线程池的核心参数", "Java", history).duplicate(),
                "同技能下完全相同的题面必须拦截");
    }

    @Test
    void r3_exactDuplicateComparesByNormalizedSkillIdentity() {
        // R3-3：范围按归一化技能身份划定，大小写 / 前后空白不改变范围
        QuestionHistory history = historyOfQuestion("Java", "请说明 Java 线程池的核心参数");

        DuplicateVerdict verdict = governor.checkQuestionText(
                "请说明 Java 线程池的核心参数", "  JAVA  ", history);

        assertTrue(verdict.duplicate(), "同一技能身份（大小写、空白差异）仍须拦截完全重复");
        assertEquals("EXACT", verdict.kind());
    }

    @Test
    void r3_exactDuplicateUnderUnknownSkillDoesNotFallBackToWholeSession() {
        // 目标技能身份无法确定时，范围为空：不得退回"全会话"拦截（那正是本次要修掉的旧行为）
        QuestionHistory history = historyOfQuestion("Java", "请说明 Java 线程池的核心参数");

        assertFalse(governor.checkQuestionText("请说明 Java 线程池的核心参数", "   ", history).duplicate(),
                "技能身份为空时不得跨技能拦截");
    }

    @Test
    void r3_highSimilarityDetectedWithinSameSkill() {
        QuestionHistory history = historyOfQuestion("Java",
                "请结合项目说明 Java 线程池的核心参数与拒绝策略");

        DuplicateVerdict verdict = governor.checkQuestionText(
                "请结合项目说明 Java 线程池的核心参数和拒绝策略", "Java", history);

        assertTrue(verdict.duplicate(), "字符二元组相似度应识别措辞微调的重复");
        assertEquals("SIMILAR", verdict.kind());
    }

    @Test
    void r3_similarityScopedToSameSkill() {
        QuestionHistory history = historyOfQuestion("Java",
                "请结合项目说明 Java 线程池的核心参数与拒绝策略");

        DuplicateVerdict verdict = governor.checkQuestionText(
                "请结合项目说明 Java 线程池的核心参数和拒绝策略", "MySQL", history);

        assertFalse(verdict.duplicate(), "疑似重复只在同一技能范围内比较");
    }

    @Test
    void r3_differentTechTokenIsNotDuplicate() {
        QuestionHistory javaHistory = historyOfQuestion("Java", "Java 的垃圾回收机制是什么");
        assertFalse(governor.checkQuestionText("JavaScript 的事件循环机制是什么", "JavaScript", javaHistory)
                .duplicate(), "Java ≠ JavaScript");

        QuestionHistory versionHistory = historyOfQuestion("Spring Boot", "Spring Boot 2.7 的自动装配原理");
        assertFalse(governor.checkQuestionText("Spring Boot 3.0 的自动装配原理", "Spring Boot", versionHistory)
                .duplicate(), "版本号不同不得被判成同一道题");
    }

    @Test
    void r3_differentTopicWithinSameSkillIsNotDuplicate() {
        QuestionHistory history = historyOfQuestion("MySQL", "MySQL 索引失效的常见场景有哪些");

        assertFalse(governor.checkQuestionText("MySQL 事务隔离级别如何选择", "MySQL", history).duplicate(),
                "同技能但考察点不同的问题不得被误杀");
    }

    // ==================== R5：技能切换优先级 ====================

    @Test
    void r5_prefersUncoveredHighSkillByImportance() {
        String next = governor.pickNextSkill("spring boot", governor.historyOf(rounds("Spring Boot", 3)),
                JD, List.of("Spring Boot"));

        assertEquals("MySQL", next, "优先选择未覆盖的高重要度技能");
    }

    @Test
    void r5_fallsBackToCoveredSkillWithRemainingQuota() {
        // 全部技能已覆盖，Spring Boot 连续额度已用尽，MySQL 仍有额度
        List<InterviewMessage> messages = new ArrayList<>(rounds("Spring Boot", 3));
        messages.addAll(rounds("MySQL", 1));

        String next = governor.pickNextSkill("spring boot", governor.historyOf(messages),
                JD, List.of("Spring Boot", "MySQL", "Redis"));

        assertEquals("MySQL", next, "全部覆盖时优先选择仍有追问额度的技能，而不是提前结束");
    }

    @Test
    void r5_returnsNullWhenNoSkillHasQuota() {
        // 每个技能都已用满累计追问额度（4 道题 = 1 初始 + 3 次追问）
        List<InterviewMessage> messages = new ArrayList<>(rounds("Spring Boot", 4));
        messages.addAll(rounds("MySQL", 4));
        messages.addAll(rounds("Redis", 4));

        String next = governor.pickNextSkill("redis", governor.historyOf(messages),
                JD, List.of("Spring Boot", "MySQL", "Redis"));

        assertNull(next, "没有可用技能时必须返回 null，由调用方按受控失败处理");
    }

    // ==================== 候选技能序列 ====================

    @Test
    void candidateSkillsStartWithPrimaryThenFallbacksLimited() {
        List<String> candidates = governor.candidateSkills("Spring Boot",
                governor.historyOf(rounds("Spring Boot", 1)), JD, List.of("Spring Boot"), 3);

        assertEquals("Spring Boot", candidates.get(0));
        assertTrue(candidates.contains("MySQL"), "未覆盖的高重要度技能必须进入候选：" + candidates);
        assertTrue(candidates.size() <= 3, "候选技能数量必须有上限：" + candidates);
    }

    @Test
    void candidateSkillsExcludePrimaryWhenQuotaExhausted() {
        List<String> candidates = governor.candidateSkills("Spring Boot",
                governor.historyOf(rounds("Spring Boot", 3)), JD, List.of("Spring Boot"), 3);

        assertFalse(candidates.contains("Spring Boot"), "额度用尽的技能不得再作为候选：" + candidates);
        assertEquals("MySQL", candidates.get(0));
    }

}
