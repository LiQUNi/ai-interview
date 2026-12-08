package com.aiinterview.aiinterviewsystem.ai.interview.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.util.List;

/**
 * AI 回答分析的结构化结果。
 * 只是"建议"：suggestedNextAction / nextSkill 最终由后端状态机与业务规则裁决。
 *
 * <p><b>下一步动作只有一个来源：{@link #suggestedNextAction}</b>（审计 F-01 / 业务规则 R6）。
 * 历史上并存过的 {@code needFollowUp} 布尔字段已删除——它与 suggestedNextAction 表达同一含义，
 * 却从未被生产代码读取，属于"强制模型填写、随后丢弃"的字段。
 * 历史 ANALYSIS 记录中仍可能带有该字段，反序列化按"未知字段忽略"处理，不作为任何决策依据。
 */
@Data
public class AnswerAnalysisResult {

    @NotBlank(message = "currentSkill不能为空")
    private String currentSkill;

    /**
     * 本次回答体现出的能力层级 L1-L5
     */
    @NotBlank(message = "capabilityLevel不能为空")
    @Pattern(regexp = "L[1-5]", message = "capabilityLevel必须是L1-L5")
    private String capabilityLevel;

    @NotBlank(message = "answerSummary不能为空")
    private String answerSummary;

    /**
     * 回答中提取的证据点
     */
    private List<String> evidence;

    /**
     * 证据充分性：INSUFFICIENT 不足 / PARTIAL 部分 / SUFFICIENT 充分
     */
    @NotBlank(message = "evidenceSufficiency不能为空")
    @Pattern(regexp = "INSUFFICIENT|PARTIAL|SUFFICIENT", message = "evidenceSufficiency不合法")
    private String evidenceSufficiency;

    /**
     * 回答亮点
     */
    private List<String> strengths;

    /**
     * 回答中的缺口 / 薄弱点
     */
    private List<String> gaps;

    /**
     * AI 建议的下一步动作：FOLLOW_UP 继续追问 / SWITCH 切换技能 / END 结束面试
     */
    @NotBlank(message = "suggestedNextAction不能为空")
    @Pattern(regexp = "FOLLOW_UP|SWITCH|END", message = "suggestedNextAction不合法")
    private String suggestedNextAction;

    /**
     * 追问方向（FOLLOW_UP 时建议填写）
     */
    private String followUpDirection;

    /**
     * 建议切换到的技能（SWITCH 时必填，且必须属于 JD 技能集合——后端校验）
     */
    private String nextSkill;

    /**
     * 建议下一层级 L1-L5（可空）
     */
    @Pattern(regexp = "L[1-5]", message = "nextLevel必须是L1-L5")
    private String nextLevel;

}
