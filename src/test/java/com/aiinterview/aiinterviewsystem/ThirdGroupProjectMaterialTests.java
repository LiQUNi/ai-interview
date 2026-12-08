package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ProjectMaterial;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialCollection;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialCollector;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 项目材料收集器纯单元测试（审计 F-05）。
 *
 * <p>锁定冻结方案的处理顺序与口径：
 * S1 规范化 → S2 统计 projectCount → S3 列表先清洗再取前 5 项再截断 →
 * S4 材料优先稳定排序 → S5 最多 8 个项目 → S6 字段长度限制 → S7 总字符限制 → S8 状态派生。
 *
 * <p>空白语义按 JDK 实际行为断言（{@code strip()} + {@code isBlank()}）：
 * U+0085 / U+00A0 / U+2007 / U+202F <b>不属于</b> {@code Character.isWhitespace()}，
 * 不会被 {@code strip()} 清理，因此不得把它们描述为"可被清理的空白"。
 */
class ThirdGroupProjectMaterialTests {

    private final ProjectMaterialCollector collector = new ProjectMaterialCollector();

    // ==================== S1：有效性过滤与规范化 ====================

    @Test
    @DisplayName("S1 null 简历 / null 项目列表 → NONE，且不抛异常")
    void collect_nullResumeOrProjects_returnsNone() {
        ProjectMaterialCollection nullResume = collector.collect(null);
        assertEquals(ProjectMaterialStatus.NONE, nullResume.status());
        assertTrue(nullResume.materials().isEmpty());
        assertEquals(0, nullResume.projectCount());

        ResumeAnalysisResult noProjects = new ResumeAnalysisResult();
        noProjects.setSummary("s");
        noProjects.setSkills(List.of("Java"));
        ProjectMaterialCollection result = collector.collect(noProjects);
        assertEquals(ProjectMaterialStatus.NONE, result.status());
        assertTrue(result.materials().isEmpty());
        assertEquals(0, result.projectCount());
    }

    @Test
    @DisplayName("S1 null 项目被过滤，不计入 projectCount")
    void collect_nullProjectItemFiltered() {
        ResumeAnalysisResult resume = resumeWith(
                project("订单系统", "重构核心链路", List.of("QPS提升"), List.of("分库分表")),
                null);

        ProjectMaterialCollection result = collector.collect(resume);

        assertEquals(1, result.projectCount());
        assertEquals(1, result.materials().size());
        assertEquals("订单系统", result.materials().get(0).getName());
    }

    @Test
    @DisplayName("S1 项目名称执行 strip，首尾空白被去除")
    void collect_nameStripped() {
        ProjectMaterialCollection result = collector.collect(
                resumeWith(project("  订单系统重构  ", null, null, null)));

        assertEquals("订单系统重构", result.materials().get(0).getName());
    }

    @Test
    @DisplayName("S1 strip 后为空的名称被丢弃（含 null 名称）")
    void collect_blankNameProjectFiltered() {
        ProjectMaterialCollection result = collector.collect(resumeWith(
                project("   ", "描述", null, null),
                project(null, "描述", null, null),
                project("有效项目", "描述", null, null)));

        assertEquals(1, result.projectCount());
        assertEquals(1, result.materials().size());
        assertEquals("有效项目", result.materials().get(0).getName());
    }

    @Test
    @DisplayName("S1 description 执行 strip")
    void collect_descriptionStripped() {
        ProjectMaterialCollection result = collector.collect(
                resumeWith(project("订单系统", "  重构核心订单链路  ", null, null)));

        assertEquals("重构核心订单链路", result.materials().get(0).getDescription());
    }

    @Test
    @DisplayName("S1 highlights / responsibilities 的空白项被清理")
    void collect_listBlankItemsRemoved() {
        ProjectMaterialCollection result = collector.collect(resumeWith(
                project("订单系统", null,
                        Arrays.asList("QPS提升3倍", "", "   ", null, "支撑千万级订单"),
                        Arrays.asList("  ", "设计分库分表方案"))));

        assertEquals(List.of("QPS提升3倍", "支撑千万级订单"), result.materials().get(0).getHighlights());
        assertEquals(List.of("设计分库分表方案"), result.materials().get(0).getResponsibilities());
    }

    // ==================== S2：projectCount 统计时点 ====================

    @Test
    @DisplayName("S2 projectCount 在排序、限数量与截断之前统计，且不因这些步骤改变")
    void collect_projectCountCountedBeforeLimitAndTruncation() {
        List<ResumeAnalysisResult.ProjectItem> items = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            // 名称全部超过 100 字符，用于同时验证"截断不影响 projectCount"
            items.add(project("项目" + i + "-" + "名".repeat(120), "描述" + i, List.of("亮点"), List.of("职责")));
        }

        ProjectMaterialCollection result = collector.collect(resumeWith(items.toArray(new ResumeAnalysisResult.ProjectItem[0])));

        assertEquals(12, result.projectCount(), "projectCount 是 S1 之后的有效项目数，不受 S5 截断影响");
        assertEquals(ProjectMaterialCollector.MAX_PROJECTS, result.materials().size());
        assertTrue(result.materials().get(0).getName().length() <= ProjectMaterialCollector.MAX_NAME_CHARS);
    }

    // ==================== S3：列表字段处理顺序 ====================

    @Test
    @DisplayName("S3 先清洗空白项再取前 5 项：不能先取前 5 再删空白（否则丢失后面的有效内容）")
    void collect_listCleanedBeforeTakingFirstFive() {
        // 前 3 项是空白，第 4～10 项是有效项；先取前 5 会只剩 2 个有效项
        List<String> highlights = new ArrayList<>(Arrays.asList("", "  ", null, "亮点1", "亮点2", "亮点3", "亮点4", "亮点5", "亮点6"));

        ProjectMaterialCollection result = collector.collect(
                resumeWith(project("订单系统", null, highlights, List.of())));

        assertEquals(List.of("亮点1", "亮点2", "亮点3", "亮点4", "亮点5"),
                result.materials().get(0).getHighlights(),
                "必须先清洗空白项，再取前 5 个有效项");
    }

    @Test
    @DisplayName("S3 列表单项截断到 200 字符")
    void collect_listItemTruncatedTo200() {
        String longItem = "细".repeat(260);

        ProjectMaterialCollection result = collector.collect(
                resumeWith(project("订单系统", null, List.of(longItem), List.of(longItem))));

        assertEquals(ProjectMaterialCollector.MAX_LIST_ITEM_CHARS,
                result.materials().get(0).getHighlights().get(0).length());
        assertEquals(ProjectMaterialCollector.MAX_LIST_ITEM_CHARS,
                result.materials().get(0).getResponsibilities().get(0).length());
    }

    @Test
    @DisplayName("S3 每个列表最多保留 5 项")
    void collect_listLimitedToFiveItems() {
        List<String> items = List.of("1", "2", "3", "4", "5", "6", "7");

        ProjectMaterialCollection result = collector.collect(
                resumeWith(project("订单系统", null, items, items)));

        assertEquals(ProjectMaterialCollector.MAX_LIST_ITEMS, result.materials().get(0).getHighlights().size());
        assertEquals(ProjectMaterialCollector.MAX_LIST_ITEMS, result.materials().get(0).getResponsibilities().size());
    }

    // ==================== S4：材料优先排序 ====================

    @Test
    @DisplayName("S4 有材料的项目优先，组内保持原始顺序（稳定分区）")
    void collect_materialProjectsSortedFirstAndStable() {
        ProjectMaterialCollection result = collector.collect(resumeWith(
                project("无材料A", null, null, null),
                project("有材料1", "描述1", null, null),
                project("无材料B", "   ", List.of(), List.of()),
                project("有材料2", null, List.of("亮点"), null)));

        assertEquals(List.of("有材料1", "有材料2", "无材料A", "无材料B"),
                result.materials().stream().map(ProjectMaterial::getName).toList());
    }

    @Test
    @DisplayName("S4 材料判断只看 description / highlights / responsibilities，techStack 不作为材料")
    void collect_techStackIsNotMaterial() {
        ResumeAnalysisResult.ProjectItem item = new ResumeAnalysisResult.ProjectItem();
        item.setName("订单系统");
        item.setTechStack(List.of("Java", "MySQL", "Redis"));

        ProjectMaterialCollection result = collector.collect(resumeWith(item));

        assertEquals(ProjectMaterialStatus.NO_MATERIAL, result.status(),
                "只有 techStack 的项目不构成真实性核验材料");
        String block = ProjectMaterialCollector.renderTextBlock(result.materials().get(0));
        assertFalse(block.contains("Redis"), "techStack 不得进入项目材料文本块");
    }

    // ==================== S5 / S6：数量与长度限制 ====================

    @Test
    @DisplayName("S5 最多保留 8 个项目")
    void collect_maxEightProjects() {
        List<ResumeAnalysisResult.ProjectItem> items = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            items.add(project("项目" + i, "描述" + i, null, null));
        }

        ProjectMaterialCollection result = collector.collect(
                resumeWith(items.toArray(new ResumeAnalysisResult.ProjectItem[0])));

        assertEquals(8, result.materials().size());
        assertEquals("项目1", result.materials().get(0).getName(), "组内保持原始顺序");
        assertEquals("项目8", result.materials().get(7).getName());
    }

    @Test
    @DisplayName("S6 名称截断到 100 字符、描述截断到 500 字符")
    void collect_nameAndDescriptionTruncated() {
        ProjectMaterialCollection result = collector.collect(
                resumeWith(project("名".repeat(150), "描".repeat(700), null, null)));

        assertEquals(ProjectMaterialCollector.MAX_NAME_CHARS, result.materials().get(0).getName().length());
        assertEquals(ProjectMaterialCollector.MAX_DESCRIPTION_CHARS,
                result.materials().get(0).getDescription().length());
    }

    // ==================== S7：总字符限制 ====================

    @Test
    @DisplayName("S7 超出 4000 字符后整体丢弃并停止后续收集（不是跳过继续）")
    void collect_totalCharsLimitStopsCollection() {
        // S6 先把 description 截到 500、列表项截到 200，因此单个项目块约 1514 字符：
        // 前两个可容纳（约 3029），第三个会超过 4000 → 停止，后面的小项目也不得继续收集
        String description = "描".repeat(500);
        List<String> highlights = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            highlights.add("亮".repeat(200));
        }
        ProjectMaterialCollection result = collector.collect(resumeWith(
                project("项目1", description, highlights, null),
                project("项目2", description, highlights, null),
                project("项目3", description, highlights, null),
                project("小项目4", "短描述", null, null)));

        assertEquals(2, result.materials().size(), "第三个项目超限后必须停止，不能继续收集后面的小项目");
        assertEquals(List.of("项目1", "项目2"),
                result.materials().stream().map(ProjectMaterial::getName).toList());
        assertTrue(ProjectMaterialCollector.renderTextBlock(result.materials()).length()
                <= ProjectMaterialCollector.MAX_TOTAL_CHARS);
    }

    @Test
    @DisplayName("S7 第一个（有材料）项目无条件保留，后续超限项目整体丢弃")
    void collect_firstMaterialProjectAlwaysKept() {
        // 单项目字段已按 S6 截断，块长约 2650 字符：两个就超过 4000
        String description = "描".repeat(500);
        List<String> items = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            items.add("项".repeat(200));
        }
        ProjectMaterialCollection result = collector.collect(resumeWith(
                project("项目1", description, items, items),
                project("项目2", description, items, items)));

        assertEquals(1, result.materials().size());
        assertEquals("项目1", result.materials().get(0).getName());
        assertEquals(ProjectMaterialStatus.HAS_MATERIAL, result.status(),
                "第一个有材料项目不得被总字符限制整体丢弃");
    }

    // ==================== S8：状态派生 ====================

    @Test
    @DisplayName("S8 只有项目名称 → NO_MATERIAL（项目列表非空不等于 HAS_MATERIAL）")
    void collect_nameOnlyProjectIsNoMaterial() {
        ProjectMaterialCollection result = collector.collect(resumeWith(
                project("订单系统", null, null, null),
                project("支付系统", "", List.of(), List.of())));

        assertEquals(ProjectMaterialStatus.NO_MATERIAL, result.status());
        assertEquals(2, result.projectCount());
        assertEquals(2, result.materials().size());
    }

    @Test
    @DisplayName("S8 任一项目有 description/highlights/responsibilities → HAS_MATERIAL")
    void collect_anyMaterialProjectIsHasMaterial() {
        assertEquals(ProjectMaterialStatus.HAS_MATERIAL, collector.collect(resumeWith(
                project("A", null, null, null),
                project("B", "描述", null, null))).status());
        assertEquals(ProjectMaterialStatus.HAS_MATERIAL, collector.collect(resumeWith(
                project("A", null, null, null),
                project("B", null, List.of("亮点"), null))).status());
        assertEquals(ProjectMaterialStatus.HAS_MATERIAL, collector.collect(resumeWith(
                project("A", null, null, null),
                project("B", null, null, List.of("职责")))).status());
    }

    // ==================== 空白语义（JDK 实际行为） ====================

    @ParameterizedTest(name = "U+{0} 属于 isWhitespace={1} → 项目被丢弃={1}")
    @MethodSource("whitespaceCases")
    @DisplayName("空白语义按 Character.isWhitespace 断言：U+3000/U+2003 属空白，U+0085/U+00A0/U+2007/U+202F 不属空白")
    void collect_blankSemanticsFollowJdkIsWhitespace(String codePointHex, boolean expectDropped) {
        String name = String.valueOf((char) Integer.parseInt(codePointHex, 16));

        ProjectMaterialCollection result = collector.collect(resumeWith(project(name, "描述", null, null)));

        if (expectDropped) {
            assertEquals(0, result.projectCount(), "U+" + codePointHex
                    + " 属于 Character.isWhitespace，strip 后名称为空，应被丢弃");
            assertEquals(ProjectMaterialStatus.NONE, result.status());
        } else {
            assertEquals(1, result.projectCount(), "U+" + codePointHex
                    + " 不属于 Character.isWhitespace，strip 不会清理，名称非空，应保留");
            assertEquals(name, result.materials().get(0).getName());
        }
    }

    private static Stream<Arguments> whitespaceCases() {
        return Stream.of(
                // 属于 Character.isWhitespace：strip 后为空 → 项目被丢弃
                Arguments.of("3000", true),   // IDEOGRAPHIC SPACE（中文模型常见的全角空格）
                Arguments.of("2003", true),   // EM SPACE
                // 不属于 Character.isWhitespace：strip 不会清理 → 名称非空 → 项目保留
                Arguments.of("0085", false),  // NEXT LINE（NEL）
                Arguments.of("00A0", false),  // NO-BREAK SPACE
                Arguments.of("2007", false),  // FIGURE SPACE
                Arguments.of("202F", false)); // NARROW NO-BREAK SPACE
    }

    // ==================== 夹具 ====================

    private ResumeAnalysisResult resumeWith(ResumeAnalysisResult.ProjectItem... projects) {
        ResumeAnalysisResult resume = new ResumeAnalysisResult();
        resume.setSummary("summary");
        resume.setSkills(List.of("Java"));
        resume.setProjects(new ArrayList<>(Arrays.asList(projects)));
        return resume;
    }

    private ResumeAnalysisResult.ProjectItem project(String name,
                                                     String description,
                                                     List<String> highlights,
                                                     List<String> responsibilities) {
        ResumeAnalysisResult.ProjectItem item = new ResumeAnalysisResult.ProjectItem();
        item.setName(name);
        item.setDescription(description);
        item.setHighlights(highlights);
        item.setResponsibilities(responsibilities);
        return item;
    }

}
