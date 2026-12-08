package com.aiinterview.aiinterviewsystem.service.interview.skill;

/**
 * JD 技能的权威视图：把 AI 解析出的原始技能条目转换为"后端可判定"的统一表示。
 *
 * 一份 JD 技能在系统内的所有判断（排序、初始技能、覆盖统计、评分技能匹配）
 * 都必须基于本视图，禁止各服务自行解析 {@code JdAnalysisResult.skills}。
 *
 * @param originalName     JD 中的原始技能名称（持久化与前端展示一律使用该值，不因归一化改写）
 * @param identity         归一化后的技能身份（仅用于内部匹配）
 * @param importance       归一化后的重要程度（未知值已降级为 MEDIUM）
 * @param unknownImportance 原始重要程度是否为未知值（true 表示发生过降级，即 medium_warn 语义）
 * @param order            在 JD 技能列表中的首次出现顺序（从 0 开始，用于稳定排序）
 */
public record JdSkillView(
        String originalName,
        String identity,
        Importance importance,
        boolean unknownImportance,
        int order) {

    public boolean isHigh() {
        return importance != null && importance.isHigh();
    }

}
