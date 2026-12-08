package com.aiinterview.aiinterviewsystem.service.evaluate.project;

import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ProjectMaterial;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 项目材料收集器（审计 F-05）：把简历项目转换为"可用于核验真实性"的最小事实集。
 *
 * <p>处理顺序严格固定（每一步都影响后续判定，不得调换）：
 * <ol>
 *   <li><b>S1 有效性过滤与规范化</b>：删除 null 项目；name 执行 {@code strip()} 并删除 strip 后为空的项；
 *       description 执行 {@code strip()}；highlights / responsibilities 逐项 {@code strip()} 并删除空白项；</li>
 *   <li><b>S2 统计 projectCount</b>：在 S1 之后、排序/取前/截断之前统计，不去重；</li>
 *   <li><b>S3 列表字段处理</b>：先清洗空白项，再取前 {@value #MAX_LIST_ITEMS} 个有效项，最后逐项截断；</li>
 *   <li><b>S4 材料优先排序</b>：有 description/highlights/responsibilities 的项目优先，组内保持原始顺序；</li>
 *   <li><b>S5 项目数量限制</b>：最多 {@value #MAX_PROJECTS} 个项目；</li>
 *   <li><b>S6 字段长度限制</b>：name ≤ {@value #MAX_NAME_CHARS}、description ≤ {@value #MAX_DESCRIPTION_CHARS}、
 *       列表 ≤ {@value #MAX_LIST_ITEMS} 项、每项 ≤ {@value #MAX_LIST_ITEM_CHARS} 字符；</li>
 *   <li><b>S7 总字符限制</b>：{@value #MAX_TOTAL_CHARS} 字符，超限项目整体丢弃并停止后续收集，
 *       但第一个项目（材料优先排序后即第一个有材料项目）无条件保留；</li>
 *   <li><b>S8 状态派生</b>：从<b>同一份</b>最终项目集合派生 status 与 materials。</li>
 * </ol>
 *
 * <p><b>空白语义</b>：统一使用 {@code strip()} + {@code isBlank()}（即 {@link Character#isWhitespace(char)} 语义），
 * 不引入自定义 Unicode 空白字符集。注意 JDK 边界：U+0085、U+00A0、U+2007、U+202F
 * <b>不属于</b> {@code Character.isWhitespace()}，因此不会被 {@code strip()} 清理。
 *
 * <p><b>长度口径</b>：总字符限制按最终发送给模型的项目材料<b>文本块</b>统计
 * （见 {@link #renderTextBlock(ProjectMaterial)}：包含"项目：/描述：/亮点：/职责："标签与列表分隔符，
 * 不包含 JSON 结构本身的花括号、引号、字段名重复），使用 {@link String#length()}。
 *
 * <p><b>异常安全</b>：本组件在报告生成权 claim 之后被调用，任何未捕获异常都会让
 * {@code report_status=1} 永久滞留。因此对 null 简历、null 项目列表、null 字段等可预期的脏数据
 * 一律做 null-safe 处理并退化为"无材料"，不抛异常；但也不吞掉编程错误——
 * 这里没有任何 catch-all，真正的系统异常仍按现有报告失败与重试机制处理。
 */
@Component
public class ProjectMaterialCollector {

    /** S5：最多保留的项目数 */
    public static final int MAX_PROJECTS = 8;

    /** S6：项目名称最大字符数 */
    public static final int MAX_NAME_CHARS = 100;

    /** S6：项目描述最大字符数 */
    public static final int MAX_DESCRIPTION_CHARS = 500;

    /** S3 / S6：highlights、responsibilities 各自最多保留的项数 */
    public static final int MAX_LIST_ITEMS = 5;

    /** S3 / S6：列表单项最大字符数 */
    public static final int MAX_LIST_ITEM_CHARS = 200;

    /** S7：项目材料文本块总字符上限 */
    public static final int MAX_TOTAL_CHARS = 4000;

    private static final String LABEL_NAME = "项目：";

    private static final String LABEL_DESCRIPTION = "描述：";

    private static final String LABEL_HIGHLIGHTS = "亮点：";

    private static final String LABEL_RESPONSIBILITIES = "职责：";

    private static final String LIST_SEPARATOR = "、";

    private static final String LINE_SEPARATOR = "\n";

    /**
     * 收集项目材料。对 null / 脏数据完全 null-safe：无有效项目时返回
     * {@link ProjectMaterialCollection#none()}，绝不抛异常。
     */
    public ProjectMaterialCollection collect(ResumeAnalysisResult resumeAnalysis) {
        // S1：有效性过滤与规范化
        List<ProjectMaterial> normalized = normalizeProjects(resumeAnalysis);

        // S2：projectCount 在此统计（排序、取前、截断之前；不去重）
        int projectCount = normalized.size();

        // S3：列表字段处理（先清洗空白项，再取前 5 项，再逐项截断）
        for (ProjectMaterial material : normalized) {
            material.setHighlights(normalizeListItems(material.getHighlights()));
            material.setResponsibilities(normalizeListItems(material.getResponsibilities()));
        }

        // S4：材料优先排序（组内保持原始顺序）
        List<ProjectMaterial> ordered = materialFirst(normalized);

        // S5：最多 8 个项目
        List<ProjectMaterial> selected = ordered.size() > MAX_PROJECTS
                ? new ArrayList<>(ordered.subList(0, MAX_PROJECTS))
                : ordered;

        // S6：字段长度限制（幂等，S3 已保证列表项数与单项长度）
        List<ProjectMaterial> clamped = new ArrayList<>(selected.size());
        for (ProjectMaterial material : selected) {
            clamped.add(clamp(material));
        }

        // S7：总字符限制（尾部非必要项目整体丢弃并停止）
        List<ProjectMaterial> withinLimit = applyTotalLimit(clamped);

        // S8：状态从同一份最终集合派生
        return new ProjectMaterialCollection(deriveStatus(projectCount, withinLimit), withinLimit, projectCount);
    }

    /**
     * 项目是否具有可用于核验真实性的事实材料（只看 description / highlights / responsibilities）。
     * name 与 techStack 不作为材料。
     */
    public static boolean hasMaterial(ProjectMaterial material) {
        if (material == null) {
            return false;
        }
        return !isBlank(material.getDescription())
                || (material.getHighlights() != null && !material.getHighlights().isEmpty())
                || (material.getResponsibilities() != null && !material.getResponsibilities().isEmpty());
    }

    /**
     * 项目材料文本块的标准渲染（S7 的长度统计口径，也是"实际发送内容"的可读形式）。
     * 空字段整行省略，因此不存在"标签行但内容为空"的噪声。
     */
    public static String renderTextBlock(ProjectMaterial material) {
        StringBuilder builder = new StringBuilder();
        builder.append(LABEL_NAME).append(nullToEmpty(material.getName()));
        if (!isBlank(material.getDescription())) {
            builder.append(LINE_SEPARATOR).append(LABEL_DESCRIPTION).append(material.getDescription().strip());
        }
        if (material.getHighlights() != null && !material.getHighlights().isEmpty()) {
            builder.append(LINE_SEPARATOR).append(LABEL_HIGHLIGHTS)
                    .append(String.join(LIST_SEPARATOR, material.getHighlights()));
        }
        if (material.getResponsibilities() != null && !material.getResponsibilities().isEmpty()) {
            builder.append(LINE_SEPARATOR).append(LABEL_RESPONSIBILITIES)
                    .append(String.join(LIST_SEPARATOR, material.getResponsibilities()));
        }
        return builder.toString();
    }

    /** 全部项目材料按顺序拼接后的文本块（项目之间用换行分隔） */
    public static String renderTextBlock(List<ProjectMaterial> materials) {
        if (materials == null || materials.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (ProjectMaterial material : materials) {
            if (builder.length() > 0) {
                builder.append(LINE_SEPARATOR);
            }
            builder.append(renderTextBlock(material));
        }
        return builder.toString();
    }

    // ==================== S1 ====================

    private List<ProjectMaterial> normalizeProjects(ResumeAnalysisResult resumeAnalysis) {
        if (resumeAnalysis == null || resumeAnalysis.getProjects() == null) {
            return new ArrayList<>();
        }
        List<ProjectMaterial> result = new ArrayList<>();
        for (ResumeAnalysisResult.ProjectItem project : resumeAnalysis.getProjects()) {
            if (project == null) {
                continue;
            }
            String name = stripToEmpty(project.getName());
            if (name.isBlank()) {
                continue;
            }
            ProjectMaterial material = new ProjectMaterial();
            material.setName(name);
            material.setDescription(stripToEmpty(project.getDescription()));
            material.setHighlights(rawItems(project.getHighlights()));
            material.setResponsibilities(rawItems(project.getResponsibilities()));
            result.add(material);
        }
        return result;
    }

    /** S1 的列表预处理：只做 strip 与空白项剔除，不限制数量（数量限制在 S3） */
    private List<String> rawItems(List<String> source) {
        if (source == null || source.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> result = new ArrayList<>();
        for (String item : source) {
            if (item == null) {
                continue;
            }
            String stripped = item.strip();
            if (stripped.isBlank()) {
                continue;
            }
            result.add(stripped);
        }
        return result;
    }

    // ==================== S3 ====================

    /**
     * 列表字段处理：先清洗空白项，再取前 {@value #MAX_LIST_ITEMS} 项，最后逐项截断。
     * 顺序不可颠倒——先取前 5 项再删空白会丢掉后面的有效内容。
     */
    private List<String> normalizeListItems(List<String> items) {
        if (items == null || items.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> cleaned = new ArrayList<>();
        for (String item : items) {
            if (item == null) {
                continue;
            }
            String stripped = item.strip();
            if (stripped.isBlank()) {
                continue;
            }
            cleaned.add(stripped);
        }
        int size = Math.min(cleaned.size(), MAX_LIST_ITEMS);
        List<String> limited = new ArrayList<>(size);
        for (String item : cleaned.subList(0, size)) {
            limited.add(truncate(item, MAX_LIST_ITEM_CHARS));
        }
        return limited;
    }

    // ==================== S4 ====================

    /** 有材料的项目优先，组内保持原始顺序（稳定分区，不做排序算法意义上的重排） */
    private List<ProjectMaterial> materialFirst(List<ProjectMaterial> materials) {
        List<ProjectMaterial> withMaterial = new ArrayList<>();
        List<ProjectMaterial> withoutMaterial = new ArrayList<>();
        for (ProjectMaterial material : materials) {
            if (hasMaterial(material)) {
                withMaterial.add(material);
            } else {
                withoutMaterial.add(material);
            }
        }
        withMaterial.addAll(withoutMaterial);
        return withMaterial;
    }

    // ==================== S6 ====================

    private ProjectMaterial clamp(ProjectMaterial source) {
        ProjectMaterial material = new ProjectMaterial();
        material.setName(truncate(source.getName(), MAX_NAME_CHARS));
        material.setDescription(truncate(source.getDescription(), MAX_DESCRIPTION_CHARS));
        material.setHighlights(normalizeListItems(source.getHighlights()));
        material.setResponsibilities(normalizeListItems(source.getResponsibilities()));
        return material;
    }

    // ==================== S7 ====================

    /**
     * 总字符限制：按文本块长度累加，超限项目整体丢弃并停止后续收集。
     * 第一个项目无条件保留（材料优先排序后它就是第一个有材料项目），
     * 因此不会出现"有材料却被整体丢弃"的情况。
     */
    private List<ProjectMaterial> applyTotalLimit(List<ProjectMaterial> materials) {
        List<ProjectMaterial> kept = new ArrayList<>();
        int totalChars = 0;
        for (ProjectMaterial material : materials) {
            int blockChars = renderTextBlock(material).length();
            if (kept.isEmpty()) {
                kept.add(material);
                totalChars = blockChars;
                continue;
            }
            int addition = blockChars + LINE_SEPARATOR.length();
            if (totalChars + addition > MAX_TOTAL_CHARS) {
                break;
            }
            kept.add(material);
            totalChars += addition;
        }
        return kept;
    }

    // ==================== S8 ====================

    private ProjectMaterialStatus deriveStatus(int projectCount, List<ProjectMaterial> materials) {
        if (projectCount == 0) {
            return ProjectMaterialStatus.NONE;
        }
        for (ProjectMaterial material : materials) {
            if (hasMaterial(material)) {
                return ProjectMaterialStatus.HAS_MATERIAL;
            }
        }
        return ProjectMaterialStatus.NO_MATERIAL;
    }

    // ==================== 基础工具 ====================

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String stripToEmpty(String value) {
        return value == null ? "" : value.strip();
    }

    /** 按字符数截断（{@link String#length()}，不按码点，与 S7 统计口径一致） */
    private static String truncate(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxChars ? value : value.substring(0, maxChars);
    }

}
