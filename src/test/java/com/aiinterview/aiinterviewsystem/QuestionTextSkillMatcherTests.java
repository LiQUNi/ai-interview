package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.service.interview.consistency.QuestionConsistency;
import com.aiinterview.aiinterviewsystem.service.interview.consistency.QuestionTextSkillMatcher;
import com.aiinterview.aiinterviewsystem.service.interview.skill.ImportanceNormalizer;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillViews;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 D（C 层）：题目正文与目标技能一致性的<b>规则</b>判定。
 *
 * 纯函数，不依赖 Spring / 数据库 / AI：锁定"规则能判定时必须判定，判定不了才交给 AI"的口径。
 * 对应的端到端行为（重试、双计数器、零写入）见 {@code FirstGroupConsistencyApiTests}。
 */
class QuestionTextSkillMatcherTests {

    private final SkillNameNormalizer normalizer = new SkillNameNormalizer();

    private final ImportanceNormalizer importanceNormalizer = new ImportanceNormalizer();

    private List<JdSkillView> jdSkills(String... names) {
        JdAnalysisResult jd = new JdAnalysisResult();
        List<JdAnalysisResult.JdSkillItem> items = new java.util.ArrayList<>();
        for (String name : names) {
            JdAnalysisResult.JdSkillItem item = new JdAnalysisResult.JdSkillItem();
            item.setName(name);
            item.setImportance("高");
            items.add(item);
        }
        jd.setSkills(items);
        return JdSkillViews.from(jd, normalizer, importanceNormalizer);
    }

    // ==================== T-45 的规则部分：标签是 Java，正文却在问 MySQL ====================

    @Test
    @DisplayName("T-45 规则：正文只命中 JD 中的其他技能 → INCONSISTENT")
    void ruleCheck_bodyAsksOtherJdSkill_inconsistent() {
        QuestionConsistency verdict = QuestionTextSkillMatcher.ruleCheck(
                "MySQL 索引失效的常见场景有哪些？", "Java", jdSkills("Java", "MySQL"), normalizer);

        assertEquals(QuestionConsistency.INCONSISTENT, verdict,
                "正文问的是 MySQL，目标技能是 Java，规则必须直接判不一致");
    }

    @Test
    @DisplayName("T-28 规则：正文命中目标技能 → CONSISTENT")
    void ruleCheck_bodyMentionsTargetSkill_consistent() {
        assertEquals(QuestionConsistency.CONSISTENT, QuestionTextSkillMatcher.ruleCheck(
                "请介绍你项目中的 Java 并发实践", "Java", jdSkills("Java", "MySQL"), normalizer));
    }

    @Test
    @DisplayName("T-28b 规则：正文未出现任何 JD 技能名 → UNDETERMINED（交给 AI 兜底）")
    void ruleCheck_noSkillMentioned_undetermined() {
        assertEquals(QuestionConsistency.UNDETERMINED, QuestionTextSkillMatcher.ruleCheck(
                "线上接口响应变慢，你会如何排查和优化？", "Java", jdSkills("Java", "MySQL"), normalizer));
    }

    @Test
    @DisplayName("正文同时提到目标技能与其他技能 → 以目标技能为准，CONSISTENT")
    void ruleCheck_targetAndOtherSkillMentioned_consistent() {
        assertEquals(QuestionConsistency.CONSISTENT, QuestionTextSkillMatcher.ruleCheck(
                "用 Java 实现时，如何避免 MySQL 慢查询？", "Java", jdSkills("Java", "MySQL"), normalizer));
    }

    // ==================== 匹配口径：禁止 contains 式误判 ====================

    @Test
    @DisplayName("Java 不命中 JavaScript（ASCII 技能名要求词边界）")
    void ruleCheck_javaDoesNotMatchJavaScript() {
        assertFalse(QuestionTextSkillMatcher.containsSkill("JavaScript 的事件循环", "Java", normalizer));
        // 反向：JavaScript 也不命中 Java
        assertFalse(QuestionTextSkillMatcher.containsSkill("Java 的线程池", "JavaScript", normalizer));
        assertTrue(QuestionTextSkillMatcher.containsSkill("JavaScript 的事件循环", "JavaScript", normalizer));
    }

    @Test
    @DisplayName("Spring 不命中 Spring Boot：同一段文字归属更长的 JD 技能名")
    void ruleCheck_springDoesNotMatchSpringBoot() {
        assertEquals(QuestionConsistency.INCONSISTENT, QuestionTextSkillMatcher.ruleCheck(
                        "Spring Boot 自动装配的流程是怎样的？", "Spring",
                        jdSkills("Spring", "Spring Boot"), normalizer),
                "问 Spring Boot 不等于问 Spring");
        assertEquals(QuestionConsistency.CONSISTENT, QuestionTextSkillMatcher.ruleCheck(
                        "Spring Boot 自动装配的流程是怎样的？", "Spring Boot",
                        jdSkills("Spring", "Spring Boot"), normalizer));
    }

    @Test
    @DisplayName("大小写 / 首尾空白 / 全角空格差异不影响规则判定")
    void ruleCheck_caseAndWhitespaceNormalized() {
        assertTrue(QuestionTextSkillMatcher.containsSkill("谈谈 java 的内存模型", "  JAVA  ", normalizer));
        assertFalse(QuestionTextSkillMatcher.containsSkill("谈谈Ｊａｖａ线程池", "Java", normalizer),
                "全角字符不做隐式折叠，避免把不同写法当成同一技能");
    }

    @Test
    @DisplayName("显式别名参与规则判定（未配置别名时不合并）")
    void ruleCheck_explicitAliasApplies() {
        SkillNameNormalizer withAlias = new SkillNameNormalizer(Map.of("JDK", "Java"));
        assertTrue(QuestionTextSkillMatcher.containsSkill("JDK 的垃圾回收机制", "Java", withAlias));
        assertFalse(QuestionTextSkillMatcher.containsSkill("JDK 的垃圾回收机制", "Java", normalizer),
                "未配置别名时 JDK 与 Java 不是同一身份");
    }

    @Test
    @DisplayName("空正文 / 空目标技能 → UNDETERMINED，不抛异常")
    void ruleCheck_blankInput_undetermined() {
        assertEquals(QuestionConsistency.UNDETERMINED,
                QuestionTextSkillMatcher.ruleCheck("  ", "Java", jdSkills("Java"), normalizer));
        assertEquals(QuestionConsistency.UNDETERMINED,
                QuestionTextSkillMatcher.ruleCheck("请介绍 Java", " ", jdSkills("Java"), normalizer));
        assertEquals(QuestionConsistency.UNDETERMINED,
                QuestionTextSkillMatcher.ruleCheck(null, "Java", jdSkills("Java"), normalizer));
    }

    @Test
    @DisplayName("诊断辅助：返回正文命中的第一个 JD 技能名")
    void firstMatchedSkill_returnsHitSkill() {
        assertEquals("MySQL", QuestionTextSkillMatcher.firstMatchedSkill(
                "MySQL 的隔离级别有哪些？", jdSkills("Java", "MySQL"), normalizer));
    }

}
