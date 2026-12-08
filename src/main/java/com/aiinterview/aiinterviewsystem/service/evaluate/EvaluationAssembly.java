package com.aiinterview.aiinterviewsystem.service.evaluate;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.EvaluationRequestInput;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialStatus;

/**
 * 一次评估组装的完整结果（审计 F-05）。
 *
 * <p>{@code input} 是真正发送给模型的评分上下文；{@code materialStatus} 是后端策略层的确定性输入。
 * 两者必须由<b>同一次</b> assemble 产生，不允许在异步线程里重新查询简历再推导状态。
 *
 * <p>关键约束：{@code materialStatus} <b>不进入</b> {@link EvaluationRequestInput}——
 * 否则会随 {@code toJson(input)} 泄漏成模型可见字段，模型可能据此反向影响评分。
 */
public record EvaluationAssembly(EvaluationRequestInput input, ProjectMaterialStatus materialStatus) {

    public EvaluationAssembly {
        materialStatus = materialStatus == null ? ProjectMaterialStatus.NONE : materialStatus;
    }

}
