package com.aiinterview.aiinterviewsystem.service.evaluate.project;

/**
 * 项目真实性可核验性判定（审计 F-05），由模型在综合评分输出中给出，后端策略层消费。
 *
 * <p>该值只是模型的"可核验性判断"，不代表后端已确证解释中的事实：
 * 后端只做确定性策略（中性化 / 保留 / 拒绝），并通过 explanation 中的
 * {@code [E1]} / {@code [E2]} 标签检查是否给出了结构化矛盾依据。
 */
public enum ProjectVerifiability {

    /** 有材料且回答与材料不矛盾（只凭项目名称不得给出该值） */
    VERIFIABLE,

    /** 存在明确、具体、无法合理解释的事实矛盾（必须带 [E1] 或 [E2] 标签） */
    CONTRADICTION,

    /** 材料不足、无法核验（缺失该字段时按此值处理） */
    INSUFFICIENT_MATERIAL

}
