package com.aiinterview.aiinterviewsystem.ai.interview.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 题目一致性判定结果（决策 D-05 的三态）。
 *
 * 只由 AI 在"规则无法判断"时返回；规则能判断的场景不会调用模型。
 * verdict 必须且只能是 CONSISTENT / INCONSISTENT / UNDETERMINED 之一，
 * 其他取值一律按结构非法拒绝（不允许模型用自由文本表达"应该差不多"）。
 */
@Data
public class QuestionConsistencyResult {

    @NotBlank(message = "verdict不能为空")
    @Pattern(regexp = "CONSISTENT|INCONSISTENT|UNDETERMINED", message = "verdict不合法")
    private String verdict;

    /**
     * 判定理由（可空，仅用于日志与排查，不参与业务判断）
     */
    private String reason;

}
