package com.aiinterview.aiinterviewsystem.ai.interview.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * AI 首题 / 追问 / 切换问题生成的结构化结果。
 * currentSkill 必须属于当前 JD 的技能集合——该约束由后端决策层校验，不信任 AI。
 */
@Data
public class QuestionGenerationResult {

    @NotBlank(message = "currentSkill不能为空")
    private String currentSkill;

    /**
     * 能力层级 L1-L5，允许跨层
     */
    @NotBlank(message = "capabilityLevel不能为空")
    @Pattern(regexp = "L[1-5]", message = "capabilityLevel必须是L1-L5")
    private String capabilityLevel;

    @NotBlank(message = "question不能为空")
    private String question;

    /**
     * 问题类型：CONCEPT 概念 / PRINCIPLE 原理 / PROJECT 项目实践 / SCENARIO 场景解决 / DEPTH 深度高阶
     */
    @NotBlank(message = "questionType不能为空")
    @Pattern(regexp = "CONCEPT|PRINCIPLE|PROJECT|SCENARIO|DEPTH", message = "questionType不合法")
    private String questionType;

    /**
     * 出题理由（可空）
     */
    private String reason;

    /**
     * 这道题<b>实际由哪种后端动作产生</b>（审计 F-01 / R2 / R4 的持久化事实来源）。
     *
     * <p>取值只有三种，全部由<b>后端</b>在持久化前写入，<b>绝不采用 AI 返回值</b>：
     * <ul>
     *   <li>{@code INITIAL}：会话首题；</li>
     *   <li>{@code FOLLOW_UP}：同一技能上的追问（后端决策为 FOLLOW_UP，且最终题目技能与目标技能一致）；</li>
     *   <li>{@code SWITCH}：切换技能后的首题，包括"决策为 FOLLOW_UP 但候选回退到其他技能"的情况。</li>
     * </ul>
     *
     * <p>为什么必须持久化：追问额度（R2）与追问方向（R4）只能按"实际执行并落库的动作"统计。
     * 旧实现用"该技能问题数 − 1"推断追问次数，会把 SWITCH 产生的问题错算成追问；
     * 用 ANALYSIS 的 {@code suggestedNextAction} 推断方向，会把 AI 建议但未执行的方向错算成已使用。
     *
     * <p>可空：AI 原始 JSON 不含该字段，历史记录也没有；解析侧必须按"旧记录"处理，
     * 因此<b>不能</b>加 {@code @NotBlank}（否则 AI 响应会在 Bean Validation 阶段被拒）。
     * 非法值同样按旧记录处理，不得静默认定为 FOLLOW_UP。
     */
    @Pattern(regexp = "INITIAL|FOLLOW_UP|SWITCH", message = "producedBy不合法")
    private String producedBy;

}
