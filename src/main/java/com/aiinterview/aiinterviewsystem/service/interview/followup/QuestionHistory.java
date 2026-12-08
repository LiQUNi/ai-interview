package com.aiinterview.aiinterviewsystem.service.interview.followup;

import java.util.List;
import java.util.Map;

/**
 * 会话问题历史（由已持久化的 QUESTION / ANALYSIS 消息重建，纯数据，无数据库访问）。
 *
 * <p>为什么必须从持久化消息重建：追问次数是<b>业务事实</b>，只能反映"真的生成并落库了的问题"。
 * AI 建议、失败请求、回滚事务都不构成事实，因此不引入内存计数器作为最终口径。
 *
 * <p>口径定义（与业务规则 R1 / R2 / R4 一一对应）：
 * <ul>
 *   <li>{@link #consecutiveCount(String)}：同一技能在问题序列<b>尾部连续</b>出现的次数
 *       （包含最后一道问题）。1 表示只有初始问题，2 表示已有 1 次追问，依此类推。</li>
 *   <li>{@link #questionCount(String)}：该技能在整个会话中的问题总数。</li>
 *   <li>{@link #confirmedFollowUpCount(String)}：<b>确认</b>为 FOLLOW_UP 的题目数
 *       （{@code producedBy=FOLLOW_UP}）。</li>
 *   <li>{@link #unknownFollowUpCount(String)}：动作<b>无法可靠重建</b>的题目数（UNKNOWN）。</li>
 *   <li>{@link #followUpCount(String)}：实际额度消耗 = 确认追问 + 未知记录（保守各计 1 次）。
 *       <b>SWITCH 与 INITIAL 一律不计入</b>。</li>
 * </ul>
 *
 * <p>旧实现的 {@code followUpCount = questionCount - 1} 已废弃：它把"切换离开再切回来"的
 * SWITCH 题目也算成追问，导致追问额度被提前耗尽（审计 R2）。
 *
 * @param questions           按时间顺序的问题记录
 * @param directionsBySkill   技能身份 → 已使用过的追问方向（按时间顺序）
 */
public record QuestionHistory(List<QuestionRecord> questions, Map<String, List<String>> directionsBySkill) {

    /** 后端动作：会话首题 */
    public static final String PRODUCED_BY_INITIAL = "INITIAL";

    /** 后端动作：同一技能上的追问 */
    public static final String PRODUCED_BY_FOLLOW_UP = "FOLLOW_UP";

    /** 后端动作：切换技能后的首题 */
    public static final String PRODUCED_BY_SWITCH = "SWITCH";

    /**
     * 动作无法可靠重建（只存在于内存，<b>绝不写入 structured_data</b>）。
     * 语义：保守消耗 1 次追问额度，但不进入任何具体追问方向。
     */
    public static final String PRODUCED_BY_UNKNOWN = "UNKNOWN";

    public QuestionHistory {
        List<QuestionRecord> resolved = new java.util.ArrayList<>();
        String previousIdentity = null;
        boolean chainBroken = false;
        for (QuestionRecord question : questions == null ? List.<QuestionRecord>of() : questions) {
            String producedBy = resolveProducedBy(
                    question.identity(), previousIdentity, chainBroken, question.producedBy());
            resolved.add(new QuestionRecord(
                    question.identity(), question.skill(), question.text(), producedBy));
            if (question.identity() == null) {
                previousIdentity = null;
                chainBroken = true;
            } else {
                previousIdentity = question.identity();
                chainBroken = false;
            }
        }
        questions = List.copyOf(resolved);
        directionsBySkill = directionsBySkill == null ? Map.of() : Map.copyOf(directionsBySkill);
    }

    /**
     * 解析一道题的后端动作：优先使用持久化值，缺失或非法时按旧记录邻接重建。
     *
     * <p>邻接重建的依据：切换逻辑（{@code resolveSwitchTarget} / {@code pickNextSkill} /
     * {@code candidateSkills}）全部排除当前技能，因此"与上一题同技能"只可能来自 FOLLOW_UP。
     *
     * @param identity         当前题技能身份（可空）
     * @param previousIdentity 上一条有效题目的技能身份（可空）
     * @param chainBroken      上一条 QUESTION 技能身份缺失，禁止跨越推断
     * @param persisted        持久化的 {@code producedBy}（缺失/非法时为 null）
     */
    public static String resolveProducedBy(String identity,
                                           String previousIdentity,
                                           boolean chainBroken,
                                           String persisted) {
        if (PRODUCED_BY_INITIAL.equals(persisted)
                || PRODUCED_BY_FOLLOW_UP.equals(persisted)
                || PRODUCED_BY_SWITCH.equals(persisted)) {
            return persisted;
        }
        if (identity == null) {
            return PRODUCED_BY_UNKNOWN;
        }
        if (chainBroken) {
            return PRODUCED_BY_UNKNOWN;
        }
        if (previousIdentity == null) {
            return PRODUCED_BY_INITIAL;
        }
        return identity.equals(previousIdentity) ? PRODUCED_BY_FOLLOW_UP : PRODUCED_BY_SWITCH;
    }

    /**
     * 空历史（首题场景）。
     */
    public static QuestionHistory empty() {
        return new QuestionHistory(List.of(), Map.of());
    }

    /**
     * 一道已持久化的问题。
     *
     * @param identity   技能身份（归一化后）
     * @param skill      技能原始展示名
     * @param text       问题正文
     * @param producedBy 该题实际由哪种后端动作产生（{@code INITIAL} / {@code FOLLOW_UP} /
     *                   {@code SWITCH} / {@code UNKNOWN}）
     */
    public record QuestionRecord(String identity, String skill, String text, String producedBy) {

        /**
         * 兼容构造：未提供动作时按 UNKNOWN 处理（保守消耗额度、不进入方向历史）。
         */
        public QuestionRecord(String identity, String skill, String text) {
            this(identity, skill, text, PRODUCED_BY_UNKNOWN);
        }

        public boolean isFollowUp() {
            return PRODUCED_BY_FOLLOW_UP.equals(producedBy);
        }

        public boolean isUnknown() {
            return PRODUCED_BY_UNKNOWN.equals(producedBy);
        }
    }

    /**
     * 同一技能在问题序列尾部连续出现的次数（含最后一道）。历史为空或尾部技能不同时返回 0。
     */
    public int consecutiveCount(String identity) {
        if (identity == null || questions.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int i = questions.size() - 1; i >= 0; i--) {
            if (!identity.equals(questions.get(i).identity())) {
                break;
            }
            count++;
        }
        return count;
    }

    /**
     * 该技能在整个会话中的问题总数。
     */
    public int questionCount(String identity) {
        if (identity == null) {
            return 0;
        }
        return (int) questions.stream().filter(q -> identity.equals(q.identity())).count();
    }

    /**
     * 该技能<b>确认</b>的追问次数（{@code producedBy=FOLLOW_UP}）。
     */
    public int confirmedFollowUpCount(String identity) {
        if (identity == null) {
            return 0;
        }
        return (int) questions.stream()
                .filter(q -> identity.equals(q.identity()) && q.isFollowUp())
                .count();
    }

    /**
     * 该技能动作无法可靠重建的题目数。这些记录保守消耗额度，但不进入方向历史。
     */
    public int unknownFollowUpCount(String identity) {
        if (identity == null) {
            return 0;
        }
        return (int) questions.stream()
                .filter(q -> identity.equals(q.identity()) && q.isUnknown())
                .count();
    }

    /**
     * 该技能的累计追问额度消耗 = 确认追问 + 未知记录。
     *
     * <p>UNKNOWN 保守计 1 次：宁可提前收紧追问，也不能因为历史数据不可解析而放宽额度。
     */
    public int followUpCount(String identity) {
        return confirmedFollowUpCount(identity) + unknownFollowUpCount(identity);
    }

    /**
     * 该技能已提出过的问题正文（按时间顺序）。
     */
    public List<QuestionRecord> questionsOf(String identity) {
        if (identity == null) {
            return List.of();
        }
        return questions.stream().filter(q -> identity.equals(q.identity())).toList();
    }

    /**
     * 该技能已使用过的追问方向。
     */
    public List<String> directionsOf(String identity) {
        if (identity == null) {
            return List.of();
        }
        return directionsBySkill.getOrDefault(identity, List.of());
    }

    /**
     * 全部问题正文（会话范围，按时间顺序）。
     */
    public List<String> allQuestionTexts() {
        return questions.stream().map(QuestionRecord::text).toList();
    }

    /**
     * 即将生成的问题在会话中的序号（从 1 开始）。
     */
    public int nextQuestionIndex() {
        return questions.size() + 1;
    }

}
