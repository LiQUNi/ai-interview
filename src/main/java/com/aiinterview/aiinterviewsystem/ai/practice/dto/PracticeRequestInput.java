package com.aiinterview.aiinterviewsystem.ai.practice.dto;

import lombok.Data;

/**
 * 练习生成 Prompt 的结构化输入。
 */
@Data
public class PracticeRequestInput {

    /**
     * 薄弱点关联技能
     */
    private String skill;

    /**
     * 薄弱点类型：CONCEPT / DEPTH / PROJECT_PRACTICE / COMMUNICATION
     */
    private String weaknessType;

    /**
     * 薄弱点描述
     */
    private String description;

    /**
     * 证据摘要（低分评分中提取的证据）
     */
    private String evidenceSummary;

}
