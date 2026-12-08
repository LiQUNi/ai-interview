package com.aiinterview.aiinterviewsystem.service.evaluate.project;

/**
 * 项目真实性核验材料状态（审计 F-05）。
 *
 * <p>语义边界：
 * <ul>
 *   <li>{@link #NONE}：规范化与有效性过滤之后没有任何有效项目；</li>
 *   <li>{@link #NO_MATERIAL}：存在有效项目，但最终项目材料中没有有效的
 *       description / highlights / responsibilities 文本（例如只有项目名称）；</li>
 *   <li>{@link #HAS_MATERIAL}：至少一个最终保留项目具有有效的
 *       description / highlights 或 responsibilities 文本。</li>
 * </ul>
 *
 * <p>注意：项目名称只用于项目识别，techStack 不构成真实性核验材料，
 * 因此"项目列表非空"不等于 {@link #HAS_MATERIAL}。
 */
public enum ProjectMaterialStatus {

    /** 没有任何有效项目 */
    NONE,

    /** 有有效项目，但没有可用于核验真实性的事实材料 */
    NO_MATERIAL,

    /** 至少一个项目具有可用于核验真实性的事实材料 */
    HAS_MATERIAL

}
