package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageAnalyzer;
import com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageResult;
import com.aiinterview.aiinterviewsystem.service.interview.skill.Importance;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CoverageAnalyzer 单元测试（U 层，不启动 Spring、不连数据库）。
 *
 * 锁定第一组阶段 C 的核心口径：只有 QUESTION → ANSWER → ANALYSIS 三元组全部有效、
 * 技能属于 JD、问题与分析技能身份一致、题目正文与目标技能不冲突时，该技能才算"已考察"；
 * 只统计 high 技能；INSUFFICIENT 仍计入覆盖；answer_score 不参与覆盖计算。
 */
class CoverageAnalyzerTests {

    private final CoverageAnalyzer analyzer = new CoverageAnalyzer(new SkillNameNormalizer());

    /** JD：Java(高)、Spring Boot(高)、MySQL(中) */
    private static final List<JdSkillView> JD = List.of(
            new JdSkillView("Java", "java", Importance.HIGH, false, 0),
            new JdSkillView("Spring Boot", "spring boot", Importance.HIGH, false, 1),
            new JdSkillView("MySQL", "mysql", Importance.MEDIUM, false, 2));

    private InterviewMessage message(String type, String skill, String content) {
        InterviewMessage message = new InterviewMessage();
        message.setMessageType(type);
        message.setSkill(skill);
        message.setContent(content);
        return message;
    }

    private InterviewMessage question(String skill, String text) {
        return message("QUESTION", skill, text);
    }

    private InterviewMessage answer(String content) {
        return message("ANSWER", null, content);
    }

    private InterviewMessage analysis(String skill, String summary) {
        return message("ANALYSIS", skill, summary);
    }

    private List<InterviewMessage> round(String skill, String questionText) {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question(skill, questionText));
        messages.add(answer("我的回答"));
        messages.add(analysis(skill, "回答摘要"));
        return messages;
    }

    @Test
    void validTripleCoversHighSkill() {
        CoverageResult result = analyzer.analyze(round("Java", "请介绍 Java 的并发工具"), JD);

        assertEquals(List.of("Java", "Spring Boot"), result.requiredHighSkills());
        assertEquals(List.of("Java"), result.coveredHighSkills());
        assertEquals(List.of("Spring Boot"), result.uncoveredHighSkills());
        assertFalse(result.complete());
        assertEquals(1, result.validAnswerCount());
        assertEquals(1, result.persistedAnswerCount());
    }

    @Test
    void allHighSkillsCovered_marksComplete() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.addAll(round("Java", "请介绍 Java 的并发工具"));
        messages.addAll(round("Spring Boot", "Spring Boot 自动装配原理是什么"));
        messages.addAll(round("MySQL", "MySQL 索引失效的常见场景"));

        CoverageResult result = analyzer.analyze(messages, JD);

        assertEquals(List.of("Java", "Spring Boot"), result.coveredHighSkills());
        assertTrue(result.uncoveredHighSkills().isEmpty());
        assertTrue(result.complete());
        assertEquals(3, result.validAnswerCount());
        assertEquals(List.of("Java", "Spring Boot", "MySQL"), result.coveredSkills(),
                "非 high 技能也计入已覆盖技能（用于避免重复切换），但不参与 complete 判定");
    }

    @Test
    void trailingUnansweredQuestion_isSkipped() {
        List<InterviewMessage> messages = new ArrayList<>(round("Java", "请介绍 Java 的并发工具"));
        messages.add(question("Spring Boot", "Spring Boot 自动装配原理是什么"));

        CoverageResult result = analyzer.analyze(messages, JD);

        assertEquals(1, result.validAnswerCount(), "尾部未回答的问题不计入覆盖");
        assertEquals(List.of("Java"), result.coveredHighSkills());
        assertEquals(1, result.persistedAnswerCount());
    }

    @Test
    void missingAnalysis_isSkipped() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "请介绍 Java 的并发工具"));
        messages.add(answer("我的回答"));
        messages.add(question("Java", "继续谈谈 Java 线程池"));
        messages.add(answer("第二段回答"));
        messages.add(analysis("Java", "第二段回答摘要"));

        CoverageResult result = analyzer.analyze(messages, JD);

        assertEquals(1, result.validAnswerCount(), "缺少分析记录的轮次不构成有效三元组");
        assertEquals(2, result.persistedAnswerCount(), "但回答本身已经持久化，仍计入回答条数");
    }

    @Test
    void questionAndAnalysisSkillMismatch_isSkipped() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "请介绍 Java 的并发工具"));
        messages.add(answer("我的回答"));
        messages.add(analysis("MySQL", "回答摘要"));

        CoverageResult result = analyzer.analyze(messages, JD);

        assertEquals(0, result.validAnswerCount());
        assertTrue(result.coveredHighSkills().isEmpty());
    }

    @Test
    void skillOutsideJd_isSkipped() {
        CoverageResult result = analyzer.analyze(round("Kubernetes", "Kubernetes 的调度策略"), JD);

        assertEquals(0, result.validAnswerCount());
        assertTrue(result.coveredHighSkills().isEmpty());
        assertEquals(List.of("Java", "Spring Boot"), result.uncoveredHighSkills());
    }

    @Test
    void questionTextInconsistentWithTargetSkill_isSkipped() {
        // 标签写 Java，正文却在问 MySQL：规则可判定为不一致，不得计入 Java 覆盖
        CoverageResult result = analyzer.analyze(round("Java", "MySQL 索引失效的常见场景有哪些"), JD);

        assertEquals(0, result.validAnswerCount(), "正文考察别的技能时不得计入覆盖");
        assertTrue(result.coveredHighSkills().isEmpty());
    }

    @Test
    void insufficientAnswerStillCountsAsCovered() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "请介绍 Java 的并发工具"));
        messages.add(answer("不知道"));
        InterviewMessage analysis = analysis("Java", "回答明显薄弱");
        analysis.setStructuredData("{\"evidenceSufficiency\":\"INSUFFICIENT\"}");
        messages.add(analysis);

        CoverageResult result = analyzer.analyze(messages, JD);

        assertEquals(List.of("Java"), result.coveredHighSkills(),
                "INSUFFICIENT 表示该技能已被考察，仍计入覆盖");
        assertEquals(1, result.validAnswerCount());
    }

    @Test
    void nonHighSkillCoveredDoesNotCompleteCoverage() {
        CoverageResult result = analyzer.analyze(round("MySQL", "MySQL 索引失效的常见场景"), JD);

        assertEquals(1, result.validAnswerCount());
        assertTrue(result.coveredHighSkills().isEmpty(), "只有 high 技能参与覆盖目标");
        assertEquals(List.of("MySQL"), result.coveredSkills());
        assertFalse(result.complete());
    }

    @Test
    void skillIdentityVariantCountsAsSameSkill() {
        List<InterviewMessage> messages = new ArrayList<>();
        messages.add(question("Java", "请介绍 Java 的并发工具"));
        messages.add(answer("我的回答"));
        messages.add(analysis("  java ", "回答摘要"));

        CoverageResult result = analyzer.analyze(messages, JD);

        assertEquals(List.of("Java"), result.coveredHighSkills(), "同一技能身份的变体应视为一致");
        assertEquals(1, result.validAnswerCount());
    }

    @Test
    void emptyMessages_producesEmptyCoverage() {
        CoverageResult result = analyzer.analyze(List.of(), JD);

        assertEquals(0, result.validAnswerCount());
        assertEquals(0, result.persistedAnswerCount());
        assertEquals(List.of("Java", "Spring Boot"), result.uncoveredHighSkills());
        assertFalse(result.complete());
    }

    @Test
    void emptyHighSkillSet_isCompleteWithoutAnswers() {
        List<JdSkillView> noHigh = List.of(new JdSkillView("MySQL", "mysql", Importance.MEDIUM, false, 0));
        CoverageResult result = analyzer.analyze(List.of(), noHigh);

        assertTrue(result.requiredHighSkills().isEmpty());
        assertTrue(result.complete(), "high 集合为空时覆盖目标天然完成");
        assertEquals(0, result.validAnswerCount());
    }

}
