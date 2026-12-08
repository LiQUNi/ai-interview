package com.aiinterview.aiinterviewsystem;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.service.interview.skill.Importance;
import com.aiinterview.aiinterviewsystem.service.interview.skill.ImportanceNormalizer;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillViews;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 技能身份与重要程度归一化的单元测试（U 层，不启动 Spring、不连数据库）。
 *
 * 覆盖 T-06、T-07、T-11、T-13、T-15，并补充 T-09 / T-10 / T-12 在归一化组件层的直接断言：
 * - 技能等价关系只能来自显式配置的别名，默认不做任何近似合并；
 * - 重要程度只接受白名单取值，未知值（含 null/空白/英文/数字）降级为 medium 且逐条告警；
 * - 重复技能按最终身份合并，重要性取最高、保留首次出现顺序与原始展示名。
 */
class SkillIdentityAndImportanceTests {

    private final SkillNameNormalizer defaultNormalizer = new SkillNameNormalizer();

    private final ImportanceNormalizer importanceNormalizer = new ImportanceNormalizer();

    private ListAppender<ILoggingEvent> logAppender;

    private Logger normalizerLogger;

    @BeforeEach
    void attachLogAppender() {
        normalizerLogger = (Logger) LoggerFactory.getLogger(ImportanceNormalizer.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        normalizerLogger.addAppender(logAppender);
    }

    @AfterEach
    void detachLogAppender() {
        normalizerLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    private List<String> warnMessages() {
        return logAppender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    // ==================== 技能身份（T-06 / T-07） ====================

    @Test
    void t06_explicitAliasEnablesMatchingOnlyWhenConfigured() {
        // 未配置别名：不合并
        assertFalse(defaultNormalizer.sameSkill("JS", "JavaScript"));

        // 配置显式别名：允许匹配
        SkillNameNormalizer aliased = new SkillNameNormalizer(Map.of("JS", "JavaScript"));
        assertTrue(aliased.sameSkill("JS", "JavaScript"));
        assertTrue(aliased.sameSkill(" js ", "javascript"));
        assertEquals(aliased.identityOf("JS"), aliased.identityOf("JavaScript"));
    }

    @Test
    void t07_jsAndJavaScriptNotMergedByDefault() {
        assertFalse(defaultNormalizer.sameSkill("JS", "JavaScript"));
        assertNotEquals(defaultNormalizer.identityOf("JS"), defaultNormalizer.identityOf("JavaScript"));
    }

    @Test
    void defaultAliasTableIsEmpty() {
        assertTrue(defaultNormalizer.aliases().isEmpty(), "默认不允许任何自动推导的别名");
    }

    @Test
    void blankSkillNamesAreNotSkills() {
        assertFalse(defaultNormalizer.sameSkill(null, null));
        assertFalse(defaultNormalizer.sameSkill("", ""));
        assertFalse(defaultNormalizer.sameSkill("   ", null));
        assertEquals(null, defaultNormalizer.identityOf("  "));
    }

    // ==================== 重要程度白名单（T-09 / T-10 / T-13） ====================

    @Test
    void t09_whitelistedBaseAndAnnotatedValuesMapToHigh() {
        assertEquals(Importance.HIGH, ImportanceNormalizer.knownLevel("高"));
        assertEquals(Importance.HIGH, ImportanceNormalizer.knownLevel(" 高 "));
        assertEquals(Importance.HIGH, ImportanceNormalizer.knownLevel("高（核心）"));
        assertEquals(Importance.HIGH, ImportanceNormalizer.knownLevel("高(核心)"));
        assertEquals(Importance.MEDIUM, ImportanceNormalizer.knownLevel("中（一般）"));
        assertEquals(Importance.LOW, ImportanceNormalizer.knownLevel("低(次要)"));
        // 白名单外的中文写法不得被模糊识别
        assertEquals(null, ImportanceNormalizer.knownLevel("高优先级"));
        assertEquals(null, ImportanceNormalizer.knownLevel("很重要"));
        assertEquals(null, ImportanceNormalizer.knownLevel("高（核心能力）"));
    }

    @Test
    void t09_knownValuesProduceNoWarning() {
        importanceNormalizer.normalize("Redis", "高（核心）");
        importanceNormalizer.normalize("MySQL", "中");
        assertTrue(warnMessages().isEmpty(), "合法值不应产生告警：" + warnMessages());
    }

    @Test
    void t10_unknownValueDegradedToMedium() {
        ImportanceNormalizer.Normalized normalized = importanceNormalizer.normalize("Redis", "3");

        assertEquals(Importance.MEDIUM, normalized.level());
        assertEquals("中", normalized.persistedValue());
        assertTrue(normalized.unknown());
        assertFalse(normalized.isHigh());
    }

    @Test
    void t11_eachUnknownValueProducesOneWarningWithSkillAndRawValue() {
        importanceNormalizer.normalize("Redis", "3");
        importanceNormalizer.normalize("Kafka", "极高");

        List<String> warnings = warnMessages();
        assertEquals(2, warnings.size(), "每个未知值必须产生且仅产生一条 WARN：" + warnings);
        assertTrue(warnings.get(0).contains("Redis"), "告警必须包含技能名：" + warnings.get(0));
        assertTrue(warnings.get(0).contains("3"), "告警必须包含原始值：" + warnings.get(0));
        assertTrue(warnings.get(1).contains("Kafka"), "告警必须包含技能名：" + warnings.get(1));
        assertTrue(warnings.get(1).contains("极高"), "告警必须包含原始值：" + warnings.get(1));
    }

    @Test
    void t12_nullOrBlankImportanceDegradedToMediumWithWarning() {
        for (String raw : new String[]{null, "", "   "}) {
            ImportanceNormalizer.Normalized normalized = importanceNormalizer.normalize("Redis", raw);
            assertEquals(Importance.MEDIUM, normalized.level(), "raw=" + raw);
            assertEquals("中", normalized.persistedValue(), "raw=" + raw);
            assertTrue(normalized.unknown(), "raw=" + raw);
        }
        assertEquals(3, warnMessages().size(), "每个降级都要告警：" + warnMessages());
    }

    @Test
    void t13_englishImportanceNotSupportedAndDegradedToMedium() {
        for (String raw : List.of("high", "medium", "low", "HIGH")) {
            ImportanceNormalizer.Normalized normalized = importanceNormalizer.normalize("Redis", raw);
            assertEquals(Importance.MEDIUM, normalized.level(), "英文等级默认不支持：raw=" + raw);
            assertTrue(normalized.unknown(), "raw=" + raw);
        }
        assertEquals(4, warnMessages().size());
    }

    // ==================== 重复技能合并（T-15） ====================

    @Test
    void t15_duplicateSkillsMergedByFinalIdentityKeepingHighestImportance() {
        JdAnalysisResult jd = new JdAnalysisResult();
        jd.setPosition("后端开发工程师");
        jd.setSkills(List.of(skill("Java", "高"), skill("Java", "低")));

        List<JdSkillView> views = JdSkillViews.from(jd, defaultNormalizer, importanceNormalizer);

        assertEquals(1, views.size(), "同一技能身份只保留一条：" + views);
        assertEquals("Java", views.get(0).originalName());
        assertEquals(Importance.HIGH, views.get(0).importance(), "重复技能取最高重要程度");
        assertEquals(List.of("Java"), JdSkillViews.highSkillNames(views));
    }

    @Test
    void t15_duplicateMergedKeepsFirstOccurrenceOrderAndDisplayName() {
        JdAnalysisResult jd = new JdAnalysisResult();
        jd.setPosition("后端开发工程师");
        jd.setSkills(List.of(
                skill("MySQL", "中"),
                skill("Java", "低"),
                skill("JAVA ", "高"),
                skill("Redis", "高")));

        List<JdSkillView> views = JdSkillViews.from(jd, defaultNormalizer, importanceNormalizer);

        assertEquals(List.of("MySQL", "Java", "Redis"),
                views.stream().map(JdSkillView::originalName).toList(),
                "保留首次出现的原始名称与顺序");
        assertEquals(Importance.HIGH,
                JdSkillViews.findByIdentity(views, defaultNormalizer.identityOf("Java")).importance());
        assertEquals(List.of("Java", "Redis"), JdSkillViews.highSkillNames(views),
                "高重要程度技能按 JD 原始顺序排列");
    }

    @Test
    void t12_storedDataWithUnknownImportanceIsDegradedOnRead() {
        // 存量读取入口：历史 JD 分析结果中的未知/缺失重要程度同样降级为 medium
        JdAnalysisResult jd = new JdAnalysisResult();
        jd.setPosition("后端开发工程师");
        jd.setSkills(List.of(skill("Redis", "很高"), skill("MySQL", null)));

        List<JdSkillView> views = JdSkillViews.from(jd, defaultNormalizer, importanceNormalizer);

        assertTrue(views.stream().allMatch(view -> view.importance() == Importance.MEDIUM));
        assertTrue(views.stream().allMatch(JdSkillView::unknownImportance));
        assertEquals(2, warnMessages().size());
    }

    private JdAnalysisResult.JdSkillItem skill(String name, String importance) {
        JdAnalysisResult.JdSkillItem item = new JdAnalysisResult.JdSkillItem();
        item.setName(name);
        item.setImportance(importance);
        return item;
    }

}
