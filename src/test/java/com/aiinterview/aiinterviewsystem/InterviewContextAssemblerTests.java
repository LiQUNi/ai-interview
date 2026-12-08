package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnalysisPromptInput;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionPromptInput;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewContextAssembler;
import com.aiinterview.aiinterviewsystem.service.interview.followup.QuestionHistory;
import com.aiinterview.aiinterviewsystem.service.interview.skill.ImportanceNormalizer;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * InterviewContextAssembler 上下文组装测试（纯单元，U 层，不启动 Spring、不连数据库）。
 *
 * 覆盖第一组阶段 B 的 T-01～T-05、T-09、T-10、T-12、T-14：
 * 技能身份必须精确匹配（归一化 + 显式别名，禁止 contains 模糊推导），
 * 重要程度必须按白名单归一（未知值降级为 medium 并排在中档）。
 *
 * 本文件原为"锁定当前实现"的基线测试，修复后按新业务规则重写断言：
 * 原 :66 / :75 / :114 / :122 / :130 五处"当前行为"断言已改为新规则的明确预期，
 * 原 @Disabled 的目标用例已启用（行为已落地，不再需要禁用标记）。
 */
class InterviewContextAssemblerTests {

    private final SkillNameNormalizer skillNameNormalizer = new SkillNameNormalizer();

    private final InterviewContextAssembler assembler =
            new InterviewContextAssembler(skillNameNormalizer, new ImportanceNormalizer());

    private JdAnalysisResult.JdSkillItem skill(String name, String importance) {
        JdAnalysisResult.JdSkillItem item = new JdAnalysisResult.JdSkillItem();
        item.setName(name);
        item.setImportance(importance);
        return item;
    }

    private JdAnalysisResult jd(JdAnalysisResult.JdSkillItem... skills) {
        JdAnalysisResult result = new JdAnalysisResult();
        result.setPosition("后端开发工程师");
        result.setSkills(List.of(skills));
        result.setRequirements(List.of());
        result.setTestDirections(List.of());
        return result;
    }

    private ResumeAnalysisResult resume(List<String> skills) {
        ResumeAnalysisResult result = new ResumeAnalysisResult();
        result.setSummary("候选人概述");
        result.setSkills(skills);
        result.setExperiences(List.of());
        result.setProjects(List.of());
        result.setEvidence(List.of());
        return result;
    }

    private ResumeAnalysisResult resumeWithEvidence(String evidenceSkill, String detail) {
        ResumeAnalysisResult result = resume(List.of());
        ResumeAnalysisResult.EvidenceItem item = new ResumeAnalysisResult.EvidenceItem();
        item.setSkill(evidenceSkill);
        item.setDetail(detail);
        result.setEvidence(List.of(item));
        return result;
    }

    // ==================== 技能身份：精确匹配（T-01～T-04） ====================

    @Test
    void t01_javaSkillNotCoveredByJavaScriptInResume() {
        // T-01：JD 要求 Java，简历写 JavaScript —— 不构成覆盖
        JdAnalysisResult jd = jd(skill("Java", "高"), skill("MySQL", "中"));
        ResumeAnalysisResult resume = resume(List.of("JavaScript"));

        assertFalse(assembler.isResumeCovered(resume, "Java"),
                "JavaScript 不得被当作 Java 的覆盖证据");
        // 无简历覆盖时退回重要程度最高的技能（Java），而不是因为模糊匹配命中
        assertEquals("Java", assembler.selectInitialSkill(jd, resume));
    }

    @Test
    void t01_resumeEvidenceOfJavaScriptNotUsedAsJavaEvidence() {
        // T-01（证据侧）：简历证据里的 JavaScript 不得进入 Java 的参考资料
        JdAnalysisResult jd = jd(skill("Java", "高"));
        ResumeAnalysisResult resume = resumeWithEvidence("JavaScript", "3 年 JavaScript 前端经验");

        QuestionPromptInput input = assembler.buildQuestionInput(
                jd, resume, "Java", "L3", List.of(), null, null, QuestionHistory.empty(), false);

        assertTrue(input.getRelatedResumeEvidence().isEmpty(),
                "JavaScript 证据不得作为 Java 的简历证据：" + input.getRelatedResumeEvidence());
    }

    @Test
    void t02_javascriptSkillNotCoveredByJavaInResume() {
        // T-02：JD 要求 JavaScript，简历写 Java —— 不构成覆盖
        JdAnalysisResult jd = jd(skill("JavaScript", "高"), skill("MySQL", "中"));
        ResumeAnalysisResult resume = resume(List.of("Java"));

        assertFalse(assembler.isResumeCovered(resume, "JavaScript"));
        assertEquals("JavaScript", assembler.selectInitialSkill(jd, resume));
    }

    @Test
    void t03_springSkillNotCoveredBySpringBootInResume() {
        // T-03：Spring ≠ Spring Boot
        ResumeAnalysisResult resume = resume(List.of("Spring Boot"));

        assertFalse(assembler.isResumeCovered(resume, "Spring"));
        assertTrue(assembler.isResumeCovered(resume, "Spring Boot"));
    }

    @Test
    void t04_springBootSkillNotCoveredBySpringInResume() {
        // T-04：Spring Boot ≠ Spring
        ResumeAnalysisResult resume = resume(List.of("Spring"));

        assertFalse(assembler.isResumeCovered(resume, "Spring Boot"));
        assertTrue(assembler.isResumeCovered(resume, "Spring"));
    }

    @Test
    void t05_caseAndWhitespaceDifferencesAreNormalized() {
        // T-05：首尾空格与大小写属于同一技能身份
        assertTrue(skillNameNormalizer.sameSkill("  java  ", "JAVA"));
        assertTrue(skillNameNormalizer.sameSkill("Spring Boot", "  spring   boot "));

        JdAnalysisResult jd = jd(skill("Spring Boot", "低"), skill("MySQL", "高"));
        ResumeAnalysisResult resume = resume(List.of("spring boot"));

        assertEquals("Spring Boot", assembler.selectInitialSkill(jd, resume),
                "大小写差异不应导致简历覆盖失效，应优先从简历已有技能切入");
    }

    // ==================== 首技能选择：正常路径 ====================

    @Test
    void resumeEvidenceCoveredSkill_preferredOverHigherImportance() {
        JdAnalysisResult jd = jd(skill("Java", "高"), skill("MySQL", "中"));
        ResumeAnalysisResult resume = resumeWithEvidence("MySQL", "3 年 MySQL 调优经验");

        assertEquals("MySQL", assembler.selectInitialSkill(jd, resume));
    }

    @Test
    void resumeWithoutCoverage_fallsBackToHighestImportance() {
        JdAnalysisResult jd = jd(skill("Java", "高"), skill("MySQL", "中"));
        ResumeAnalysisResult resume = resume(List.of("Redis"));

        assertEquals("Java", assembler.selectInitialSkill(jd, resume));
    }

    // ==================== 重要程度排序（T-09 / T-10 / T-12 / T-14） ====================

    @Test
    void t14_sameImportanceKeepsJdOriginalOrder() {
        // T-14：同重要程度保留 JD 中的原始顺序
        JdAnalysisResult jd = jd(
                skill("A", "低"),
                skill("B", "高"),
                skill("C", "中"),
                skill("D", "低"));

        assertEquals(List.of("B", "C", "A", "D"), assembler.jdSkillsByImportance(jd));
    }

    @Test
    void t09_importanceWithWhitelistedChineseSuffixRankedAsHigh() {
        // T-09：白名单内的"基准词 + 括号注解"必须识别为高
        JdAnalysisResult jd = jd(skill("Redis", "高（核心）"), skill("MySQL", "中"));

        assertEquals(List.of("Redis", "MySQL"), assembler.jdSkillsByImportance(jd));
    }

    @Test
    void t10_unknownImportanceDegradedToMediumAndRankedAboveLow() {
        // T-10：未知值归一为 medium，排序在"低"之前
        JdAnalysisResult jd = jd(skill("Redis", "3"), skill("MySQL", "低"));

        assertEquals(List.of("Redis", "MySQL"), assembler.jdSkillsByImportance(jd));
    }

    @Test
    void t12_nullImportanceDegradedToMediumAndRankedAboveLow() {
        // T-12：null / 空白归一为 medium，排序在"低"之前
        JdAnalysisResult jd = jd(skill("Redis", null), skill("MySQL", "低"));

        assertEquals(List.of("Redis", "MySQL"), assembler.jdSkillsByImportance(jd));
        assertEquals(List.of("Redis", "MySQL"),
                assembler.jdSkillsByImportance(jd(skill("Redis", "   "), skill("MySQL", "低"))));
    }

    // ==================== 输入组装：回归（不得被本次修复破坏） ====================

    @Test
    void buildQuestionInput_carriesAllFieldsAndResolvedResumeEvidence() {
        JdAnalysisResult jd = jd(skill("Spring Boot", "高"));
        ResumeAnalysisResult resume = resumeWithEvidence("Spring Boot", "5 年 Spring Boot 经验");

        QuestionPromptInput input = assembler.buildQuestionInput(
                jd, resume, "Spring Boot", "L3", List.of("MySQL"), "追问事务边界", "上一轮回答摘要",
                QuestionHistory.empty(), true);

        assertSame(jd, input.getJdAnalysis());
        assertSame(resume, input.getResumeAnalysis());
        assertEquals("Spring Boot", input.getTargetSkill());
        assertEquals("L3", input.getSuggestedLevel());
        assertEquals(List.of("MySQL"), input.getAnalyzedSkills());
        assertEquals("追问事务边界", input.getFollowUpDirection());
        assertEquals("上一轮回答摘要", input.getPreviousAnswerSummary());
        assertEquals(List.of("证据[Spring Boot]：5 年 Spring Boot 经验"), input.getRelatedResumeEvidence());
        assertTrue(input.isFollowUp());
        assertEquals(1, input.getQuestionIndex(), "无历史时即将生成的是第 1 道题");
    }

    @Test
    void buildQuestionInput_carriesPersistedQuestionHistory() {
        // 第二组 R1/R2/R4：问题历史、连续/累计追问次数、已用追问方向必须进入出题上下文
        JdAnalysisResult jd = jd(skill("Java", "高"), skill("MySQL", "中"));
        ResumeAnalysisResult resume = resume(List.of("Java"));
        QuestionHistory history = new QuestionHistory(
                List.of(
                        new QuestionHistory.QuestionRecord("java", "Java", "Java 线程池的核心参数有哪些？"),
                        new QuestionHistory.QuestionRecord("java", "Java", "Java 线程池的拒绝策略如何选择？")),
                Map.of("java", List.of("追问拒绝策略的取舍")));

        QuestionPromptInput input = assembler.buildQuestionInput(
                jd, resume, "Java", "L4", List.of("Java"), "追问队列容量", "回答停留在参数罗列",
                history, true);

        assertEquals(List.of("Java 线程池的核心参数有哪些？", "Java 线程池的拒绝策略如何选择？"),
                input.getAskedQuestions());
        assertEquals(List.of("Java 线程池的核心参数有哪些？", "Java 线程池的拒绝策略如何选择？"),
                input.getSkillAskedQuestions());
        assertEquals(List.of("追问拒绝策略的取舍"), input.getUsedFollowUpDirections());
        assertEquals(2, input.getConsecutiveQuestionCount());
        assertEquals(1, input.getCumulativeFollowUpCount());
        assertFalse(input.isFollowUpQuotaExhausted());
        assertEquals(3, input.getQuestionIndex());
    }

    @Test
    void buildQuestionInput_marksQuotaExhaustedWhenConsecutiveLimitReached() {
        JdAnalysisResult jd = jd(skill("Java", "高"));
        ResumeAnalysisResult resume = resume(List.of("Java"));
        QuestionHistory history = new QuestionHistory(
                List.of(
                        new QuestionHistory.QuestionRecord("java", "Java", "问题一 Java"),
                        new QuestionHistory.QuestionRecord("java", "Java", "问题二 Java"),
                        new QuestionHistory.QuestionRecord("java", "Java", "问题三 Java")),
                Map.of());

        QuestionPromptInput input = assembler.buildQuestionInput(
                jd, resume, "Java", "L3", List.of("Java"), null, null, history, true);

        assertEquals(3, input.getConsecutiveQuestionCount());
        assertTrue(input.isFollowUpQuotaExhausted(), "连续 3 道后必须标记额度用尽");
    }

    @Test
    void buildAnalysisInput_scopesJdRequirementsToCurrentSkill() {
        // 第二组 F-09：只保留提到当前技能的岗位要求，其他技能的要求不得进入单题分析
        JdAnalysisResult jd = jd(skill("Java", "高"), skill("MySQL", "中"));
        jd.setRequirements(List.of("熟悉 Java 并发与 JVM 调优", "了解 MySQL 索引与事务隔离级别"));
        ResumeAnalysisResult resume = resume(List.of("Java"));

        AnalysisPromptInput input = assembler.buildAnalysisInput(
                jd, resume, "Java", "L2", "请解释 volatile", "volatile 保证可见性",
                "CONCEPT", "考察可见性语义");

        assertEquals("CONCEPT", input.getQuestionType());
        assertEquals("考察可见性语义", input.getQuestionIntent());
        assertTrue(input.getJdSkillRequirement().contains("技能：Java"), input.getJdSkillRequirement());
        assertTrue(input.getJdSkillRequirement().contains("熟悉 Java 并发与 JVM 调优"),
                "当前技能的要求必须保留：" + input.getJdSkillRequirement());
        assertFalse(input.getJdSkillRequirement().contains("MySQL"),
                "其他技能的要求不得进入当前分析：" + input.getJdSkillRequirement());
    }

    @Test
    void buildAnalysisInput_withoutMatchingRequirementLeavesRequirementLineEmpty() {
        // 当前技能没有任何对应岗位要求时，不得用其他技能的要求补齐
        JdAnalysisResult jd = jd(skill("Redis", "高"), skill("MySQL", "中"));
        jd.setRequirements(List.of("了解 MySQL 索引优化"));
        ResumeAnalysisResult resume = resume(List.of());

        AnalysisPromptInput input = assembler.buildAnalysisInput(
                jd, resume, "Redis", "L2", "Redis 持久化", "RDB 与 AOF", null, null);

        assertFalse(input.getJdSkillRequirement().contains("岗位要求"),
                "没有对应要求时不得拼接其他技能要求：" + input.getJdSkillRequirement());
    }

    @Test
    void buildAnalysisInput_unknownImportanceShowsDegradedValue() {
        // 重要程度归一后，进入 Prompt 的也是归一后的值（不把未知原文喂给模型）
        JdAnalysisResult jd = jd(skill("Redis", "很高"));
        ResumeAnalysisResult resume = resume(List.of());

        AnalysisPromptInput input = assembler.buildAnalysisInput(
                jd, resume, "Redis", "L2", "Redis 持久化", "RDB 与 AOF", null, null);

        assertTrue(input.getJdSkillRequirement().contains("JD重要程度：中"),
                "未知重要程度应降级为中：" + input.getJdSkillRequirement());
    }

}
