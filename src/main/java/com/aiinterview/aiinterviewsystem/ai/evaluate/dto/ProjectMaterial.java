package com.aiinterview.aiinterviewsystem.ai.evaluate.dto;

import lombok.Data;

import java.util.List;

/**
 * 项目真实性核验材料（审计 F-05）：简历项目在评分请求中的最小事实投影。
 *
 * <p>只包含 {@code name} / {@code description} / {@code highlights} / {@code responsibilities}：
 * <ul>
 *   <li>{@code name} 只用于项目识别，<b>不构成</b>真实性证据；</li>
 *   <li>{@code techStack} <b>不</b>作为真实性核验材料，因此不进入本字段；</li>
 *   <li>与逐题的 {@code relatedResumeEvidence}（按技能过滤、带"项目[]/证据[]"标签）字段投影不同，
 *       两者不是同一份数据。</li>
 * </ul>
 *
 * <p>所有字段在进入本对象前已完成规范化与截断（见
 * {@code ProjectMaterialCollector}），此处不再做二次清洗。
 */
@Data
public class ProjectMaterial {

    /**
     * 项目名称（仅用于识别，最多 100 字符）
     */
    private String name;

    /**
     * 项目描述（最多 500 字符，无材料时为空串）
     */
    private String description;

    /**
     * 项目亮点 / 难点（最多 5 项，每项最多 200 字符）
     */
    private List<String> highlights;

    /**
     * 项目职责（最多 5 项，每项最多 200 字符）
     */
    private List<String> responsibilities;

}
