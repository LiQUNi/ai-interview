package com.aiinterview.aiinterviewsystem.service.interview.followup;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillViews;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 追问治理器：<b>纯逻辑</b>组件，负责追问次数、问题重复、追问方向重复与技能切换优先级（审计 F-01）。
 *
 * <p>职责边界（刻意保持窄）：
 * <ul>
 *   <li>不做数据库访问——输入是已查出的消息列表，输出是裁决结果；</li>
 *   <li>不决定面试是否结束——结束条件由 {@code InterviewEndRule} / {@code InterviewDecisionMaker} 负责，
 *       追问额度耗尽<b>不是</b>结束理由（否则会与第一组 F-03 的"不得过早结束"冲突）；</li>
 *   <li>不调用 AI——所有判断都是确定性的。</li>
 * </ul>
 *
 * <p>计数口径（业务规则 R1 / R2，全部来自已持久化问题序列，见 {@link QuestionHistory}）：
 * <ul>
 *   <li>连续：同一技能最多连续出现 {@value #MAX_CONSECUTIVE_QUESTIONS_PER_SKILL} 道问题
 *       （初始 1 道 + 追问 2 道）；</li>
 *   <li>累计：同一技能在整个会话中最多允许 {@value #MAX_CUMULATIVE_FOLLOW_UPS_PER_SKILL} 次追问，
 *       切换离开再回来不重置。</li>
 * </ul>
 *
 * <p>重复检测口径（业务规则 R3 / R4）：
 * <ul>
 *   <li>确定性重复：规范化后完全相同 → <b>同一技能范围内</b>拦截；</li>
 *   <li>疑似重复：字符二元组 Jaccard ≥ {@value #DUPLICATE_SIMILARITY_THRESHOLD}，
 *       且<b>技术标识集合必须一致</b>（Java ≠ JavaScript、2.7 ≠ 3.0），比较范围同样限定同一技能；</li>
 *   <li>方向重复：规范化后完全相同 → 视为该方向已用过。</li>
 * </ul>
 * 两类重复的范围必须一致（都按归一化技能身份）：跨技能的同名题面不算重复，
 * 否则"切换技能"这一治理动作会被旧技能的问题文本挡住。
 */
@Component
public class FollowUpGovernor {

    /** 同一技能最多连续出现的问题数：初始 1 道 + 追问 2 道 */
    public static final int MAX_CONSECUTIVE_QUESTIONS_PER_SKILL = 3;

    /** 同一技能在整个会话中累计允许的追问次数（初始问题不计入） */
    public static final int MAX_CUMULATIVE_FOLLOW_UPS_PER_SKILL = 3;

    /** 高相似度疑似重复的判定阈值（字符二元组 Jaccard） */
    public static final double DUPLICATE_SIMILARITY_THRESHOLD = 0.8;

    private static final String MESSAGE_TYPE_QUESTION = "QUESTION";

    private static final String MESSAGE_TYPE_ANALYSIS = "ANALYSIS";

    /** 技术标识：ASCII 字母数字串，允许内部点号连接版本号（如 2.7、1.8） */
    private static final Pattern TECH_TOKEN = Pattern.compile("[a-z0-9]+(?:\\.[0-9]+)*");

    private final SkillNameNormalizer skillNameNormalizer;

    private final JsonMapper jsonMapper;

    public FollowUpGovernor(SkillNameNormalizer skillNameNormalizer, JsonMapper jsonMapper) {
        this.skillNameNormalizer = skillNameNormalizer;
        this.jsonMapper = jsonMapper;
    }

    // ==================== 历史重建 ====================

    /**
     * 从已持久化消息重建问题历史。
     *
     * <p><b>动作来源（R2）</b>：每道 QUESTION 的 {@code producedBy} 优先取持久化字段
     * （后端在落库前写入的 INITIAL / FOLLOW_UP / SWITCH）；旧记录没有该字段时，按
     * "与上一条 QUESTION 的技能身份是否相同"做<b>邻接重建</b>：
     * <ol>
     *   <li>会话第一道题 → INITIAL；</li>
     *   <li>与上一道题技能身份相同 → FOLLOW_UP；</li>
     *   <li>与上一道题技能身份不同 → SWITCH（切换永远指向别的技能，见 R5）；</li>
     *   <li>上一条 QUESTION 技能身份缺失（链断裂）→ UNKNOWN，<b>不跨越</b>它推断。</li>
     * </ol>
     * 邻接重建成立的依据：{@code resolveSwitchTarget} / {@code pickNextSkill} / {@code candidateSkills}
     * 三处切换逻辑全部排除当前技能，因此"同技能"只可能来自 FOLLOW_UP。
     *
     * <p><b>方向来源（R4）</b>：只有 {@code producedBy=FOLLOW_UP} 的题目才可能消耗方向，
     * 且方向必须来自<b>紧邻该题、技能身份相同</b>的那条 ANALYSIS 的 {@code followUpDirection}。
     * 不再根据 ANALYSIS 的 {@code suggestedNextAction} 推断实际执行动作——AI 建议 FOLLOW_UP
     * 但后端改为 SWITCH、或后续出题失败时，该方向都不会被消耗。
     *
     * <p>解析失败的历史数据被跳过而不是抛异常——历史脏数据不能让面试无法继续。
     */
    public QuestionHistory historyOf(List<InterviewMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return QuestionHistory.empty();
        }
        List<QuestionHistory.QuestionRecord> questions = new ArrayList<>();
        Map<String, List<String>> directions = new LinkedHashMap<>();
        // 上一条有效 QUESTION 的技能身份；null 表示"还没有"或"链已断裂"
        String previousIdentity = null;
        // 上一条 QUESTION 技能身份缺失，禁止跨越它做邻接推断
        boolean chainBroken = false;
        // 最近一条 ANALYSIS 的技能身份与方向（用于与紧随其后的 FOLLOW_UP 题目配对）
        String lastAnalysisIdentity = null;
        String lastAnalysisDirection = null;

        for (InterviewMessage message : messages) {
            if (message == null) {
                continue;
            }
            if (MESSAGE_TYPE_QUESTION.equals(message.getMessageType())) {
                String identity = skillNameNormalizer.identityOf(message.getSkill());
                if (identity == null) {
                    // 技能身份缺失的题目：无法归属任何技能（不消耗任何技能的额度），
                    // 但要留痕（正文仍参与去重）并打断邻接链，禁止跨越它推断下一题的动作。
                    questions.add(new QuestionHistory.QuestionRecord(
                            null, message.getSkill(), message.getContent(),
                            QuestionHistory.PRODUCED_BY_UNKNOWN));
                    previousIdentity = null;
                    chainBroken = true;
                    continue;
                }
                String producedBy = resolveProducedBy(message, previousIdentity, chainBroken);
                questions.add(new QuestionHistory.QuestionRecord(
                        identity, message.getSkill(), message.getContent(), producedBy));
                if (QuestionHistory.PRODUCED_BY_FOLLOW_UP.equals(producedBy)
                        && lastAnalysisDirection != null
                        && identity.equals(lastAnalysisIdentity)) {
                    directions.computeIfAbsent(identity, key -> new ArrayList<>()).add(lastAnalysisDirection);
                }
                previousIdentity = identity;
                chainBroken = false;
            } else if (MESSAGE_TYPE_ANALYSIS.equals(message.getMessageType())) {
                String identity = skillNameNormalizer.identityOf(message.getSkill());
                if (identity == null) {
                    // 分析记录技能身份不可用 → 不能作为任何题目的方向来源
                    lastAnalysisIdentity = null;
                    lastAnalysisDirection = null;
                    continue;
                }
                lastAnalysisIdentity = identity;
                lastAnalysisDirection = readAnalysisDirection(message.getStructuredData());
            }
        }
        return new QuestionHistory(questions, directions);
    }

    /**
     * 解析一道 QUESTION 的后端动作：优先取持久化字段，缺失或非法时按旧记录邻接重建。
     *
     * <p>非法值<b>不得</b>静默认定为 FOLLOW_UP——那会凭空消耗追问额度并污染方向历史。
     */
    private String resolveProducedBy(InterviewMessage message, String previousIdentity, boolean chainBroken) {
        String explicit = readPersistedProducedBy(message.getStructuredData());
        if (explicit != null) {
            return explicit;
        }
        if (chainBroken) {
            // 上一条 QUESTION 技能身份缺失，无法可靠邻接 → 未知
            return QuestionHistory.PRODUCED_BY_UNKNOWN;
        }
        if (previousIdentity == null) {
            return QuestionHistory.PRODUCED_BY_INITIAL;
        }
        String identity = skillNameNormalizer.identityOf(message.getSkill());
        if (identity == null) {
            return QuestionHistory.PRODUCED_BY_UNKNOWN;
        }
        return identity.equals(previousIdentity)
                ? QuestionHistory.PRODUCED_BY_FOLLOW_UP
                : QuestionHistory.PRODUCED_BY_SWITCH;
    }

    /**
     * 读取持久化的 {@code producedBy}；字段缺失、为空、非法值或 JSON 损坏时返回 null（交给邻接重建）。
     */
    private String readPersistedProducedBy(String structuredData) {
        if (structuredData == null || structuredData.isBlank()) {
            return null;
        }
        try {
            String producedBy = jsonMapper.readTree(structuredData).path("producedBy").asText("");
            if (QuestionHistory.PRODUCED_BY_INITIAL.equals(producedBy)
                    || QuestionHistory.PRODUCED_BY_FOLLOW_UP.equals(producedBy)
                    || QuestionHistory.PRODUCED_BY_SWITCH.equals(producedBy)) {
                return producedBy;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 读取一条 ANALYSIS 记录的追问方向（只取方向本身，<b>不</b>用 {@code suggestedNextAction}
     * 推断动作是否真的执行）。
     */
    private String readAnalysisDirection(String structuredData) {
        if (structuredData == null || structuredData.isBlank()) {
            return null;
        }
        try {
            JsonNode root = jsonMapper.readTree(structuredData);
            String direction = root.path("followUpDirection").asText("");
            return direction.isBlank() ? null : direction;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 追问裁决（R1 / R2 / R4） ====================

    /**
     * 裁决是否允许继续追问当前技能。
     *
     * @param currentSkill       当前考察技能（最后一道问题的技能）
     * @param proposedDirection  AI 建议的追问方向（可空；非空时参与方向去重）
     * @param history            已持久化的问题历史
     * @param jdSkills           JD 技能视图（按重要程度排序）
     * @param coveredSkills      已覆盖技能（来自 CoverageAnalyzer 的有效三元组口径）
     */
    public FollowUpAssessment assess(String currentSkill,
                                     String proposedDirection,
                                     QuestionHistory history,
                                     List<JdSkillView> jdSkills,
                                     List<String> coveredSkills) {
        String identity = skillNameNormalizer.identityOf(currentSkill);
        if (identity == null) {
            return FollowUpAssessment.switchTo(
                    pickNextSkill(null, history, jdSkills, coveredSkills), "当前技能缺失，不能追问");
        }
        if (history.consecutiveCount(identity) >= MAX_CONSECUTIVE_QUESTIONS_PER_SKILL) {
            return FollowUpAssessment.switchTo(
                    pickNextSkill(identity, history, jdSkills, coveredSkills),
                    "同一技能连续问题已达上限（" + MAX_CONSECUTIVE_QUESTIONS_PER_SKILL + " 道）");
        }
        if (history.followUpCount(identity) >= MAX_CUMULATIVE_FOLLOW_UPS_PER_SKILL) {
            return FollowUpAssessment.switchTo(
                    pickNextSkill(identity, history, jdSkills, coveredSkills),
                    "同一技能累计追问已达上限（" + MAX_CUMULATIVE_FOLLOW_UPS_PER_SKILL + " 次）");
        }
        if (isDuplicateDirection(proposedDirection, currentSkill, history)) {
            return FollowUpAssessment.switchTo(
                    pickNextSkill(identity, history, jdSkills, coveredSkills),
                    "追问方向与历史重复：" + proposedDirection);
        }
        return FollowUpAssessment.allow();
    }

    /**
     * 追问方向是否与该技能历史方向重复（规范化后完全相同即重复）。
     */
    public boolean isDuplicateDirection(String direction, String skill, QuestionHistory history) {
        String normalized = normalizeForCompare(direction);
        if (normalized == null) {
            return false;
        }
        String identity = skillNameNormalizer.identityOf(skill);
        if (identity == null) {
            return false;
        }
        for (String used : history.directionsOf(identity)) {
            if (normalized.equals(normalizeForCompare(used))) {
                return true;
            }
        }
        return false;
    }

    // ==================== 技能切换优先级（R5） ====================

    /**
     * 追问不可用时选择下一个技能，优先级：
     * <ol>
     *   <li>尚未覆盖的高重要度技能；</li>
     *   <li>其他尚未覆盖的技能；</li>
     *   <li>已覆盖但仍有追问额度的技能（保证"全部覆盖但有效回答不足 3"时仍能继续，而不是提前结束）；</li>
     *   <li>都没有 → null（由调用方按受控失败处理，不得伪造结束）。</li>
     * </ol>
     * 选择顺序一律按重要程度降序、同级保持 JD 原始顺序，且排除当前技能。
     */
    public String pickNextSkill(String currentIdentity,
                                QuestionHistory history,
                                List<JdSkillView> jdSkills,
                                List<String> coveredSkills) {
        List<JdSkillView> skills = jdSkills == null ? List.of() : jdSkills;
        if (skills.isEmpty()) {
            return null;
        }
        List<String> coveredIdentities = JdSkillViews.identitiesOf(coveredSkills, skillNameNormalizer);
        List<String> ordered = JdSkillViews.orderedNamesByImportance(skills);

        String candidate = firstMatching(ordered, skills, identity -> !coveredIdentities.contains(identity)
                && JdSkillViews.findByIdentity(skills, identity).isHigh()
                && !identity.equals(currentIdentity));
        if (candidate != null) {
            return candidate;
        }
        candidate = firstMatching(ordered, skills, identity -> !coveredIdentities.contains(identity)
                && !identity.equals(currentIdentity));
        if (candidate != null) {
            return candidate;
        }
        return firstMatching(ordered, skills, identity -> hasFollowUpQuota(identity, history)
                && !identity.equals(currentIdentity));
    }

    /**
     * 生成候选技能序列：主目标技能（仍有额度时）在前，其后按 R5 优先级补充兜底技能。
     *
     * <p>用途：问题生成连续两次未通过门禁（不一致 / 重复）时，按该序列切换到下一个技能，
     * 保证不会无限重试同一个技能。返回空列表表示"没有可用技能"，调用方必须受控失败。
     */
    public List<String> candidateSkills(String primarySkill,
                                        QuestionHistory history,
                                        List<JdSkillView> jdSkills,
                                        List<String> coveredSkills,
                                        int maxCandidates) {
        List<JdSkillView> skills = jdSkills == null ? List.of() : jdSkills;
        Set<String> selected = new LinkedHashSet<>();
        String primaryIdentity = skillNameNormalizer.identityOf(primarySkill);
        if (primaryIdentity != null && hasFollowUpQuota(primaryIdentity, history)) {
            selected.add(primarySkill);
        }
        List<String> coveredIdentities = JdSkillViews.identitiesOf(coveredSkills, skillNameNormalizer);
        List<String> ordered = JdSkillViews.orderedNamesByImportance(skills);

        collect(ordered, skills, selected, maxCandidates, identity -> !coveredIdentities.contains(identity)
                && JdSkillViews.findByIdentity(skills, identity).isHigh()
                && !identity.equals(primaryIdentity));
        collect(ordered, skills, selected, maxCandidates, identity -> !coveredIdentities.contains(identity)
                && !identity.equals(primaryIdentity));
        collect(ordered, skills, selected, maxCandidates, identity -> hasFollowUpQuota(identity, history)
                && !identity.equals(primaryIdentity));

        return List.copyOf(selected).subList(0, Math.min(selected.size(), Math.max(0, maxCandidates)));
    }

    private void collect(List<String> ordered, List<JdSkillView> skills, Set<String> selected,
                         int maxCandidates, java.util.function.Predicate<String> filter) {
        for (String name : ordered) {
            if (selected.size() >= maxCandidates) {
                return;
            }
            String identity = skillNameNormalizer.identityOf(name);
            if (identity != null && !selected.contains(name) && filter.test(identity)) {
                selected.add(name);
            }
        }
    }

    private String firstMatching(List<String> ordered, List<JdSkillView> skills,
                                 java.util.function.Predicate<String> filter) {
        for (String name : ordered) {
            String identity = skillNameNormalizer.identityOf(name);
            if (identity != null && filter.test(identity)) {
                return name;
            }
        }
        return null;
    }

    private boolean hasFollowUpQuota(String identity, QuestionHistory history) {
        return history.consecutiveCount(identity) < MAX_CONSECUTIVE_QUESTIONS_PER_SKILL
                && history.followUpCount(identity) < MAX_CUMULATIVE_FOLLOW_UPS_PER_SKILL;
    }

    // ==================== 问题重复检测（R3） ====================

    /**
     * 检测生成的问题是否与历史重复。
     *
     * <p><b>判定范围（R3）</b>：完全重复与相似重复<b>都只在同一技能身份内</b>比较。
     * 不同技能下的同名题面不构成重复——各技能的考察点不同，同一段文字在不同技能语境下
     * 可能都是合理的提问；跨技能拦截会让"切换技能"这一治理动作失去意义。
     * 技能身份一律使用 {@link SkillNameNormalizer#identityOf} 的归一化结果，
     * 与 R1 / R2 / R4 / R5 保持同一套身份口径（大小写、空白、别名视为同一技能）。
     *
     * @param questionText 待落库的问题正文
     * @param skill        该问题归属的技能
     * @param history      已持久化的问题历史
     */
    public DuplicateVerdict checkQuestionText(String questionText, String skill, QuestionHistory history) {
        String normalized = normalizeForCompare(questionText);
        if (normalized == null) {
            return DuplicateVerdict.unique();
        }
        // 重复判定的范围：当前技能身份下的历史问题（identity 为 null 时该范围为空，不做任何重复判定）
        List<QuestionHistory.QuestionRecord> scoped =
                history.questionsOf(skillNameNormalizer.identityOf(skill));
        // 1. 确定性重复：规范化后完全相同（优先于相似判定，避免同一题被报成 SIMILAR）
        for (QuestionHistory.QuestionRecord record : scoped) {
            if (normalized.equals(normalizeForCompare(record.text()))) {
                return DuplicateVerdict.exact(record.text());
            }
        }
        // 2. 高相似度疑似重复：同一技能范围内比较
        String compact = normalized.replace(" ", "");
        for (QuestionHistory.QuestionRecord record : scoped) {
            String historyNormalized = normalizeForCompare(record.text());
            if (historyNormalized == null) {
                continue;
            }
            if (isSimilar(compact, historyNormalized.replace(" ", ""))) {
                return DuplicateVerdict.similar(record.text());
            }
        }
        return DuplicateVerdict.unique();
    }

    /**
     * 高相似度判定：技术标识集合必须一致，且字符二元组 Jaccard 不低于阈值。
     *
     * <p>技术标识一致性是"不因技术名词/版本号不同而误判"的确定性保障：
     * {@code Java} 与 {@code JavaScript}、{@code Spring Boot 2.7} 与 {@code Spring Boot 3.0}
     * 的标识集合不同，因此不会被判成同一道题。
     */
    boolean isSimilar(String leftCompact, String rightCompact) {
        if (leftCompact == null || rightCompact == null) {
            return false;
        }
        if (!techTokens(leftCompact).equals(techTokens(rightCompact))) {
            return false;
        }
        return bigramJaccard(leftCompact, rightCompact) >= DUPLICATE_SIMILARITY_THRESHOLD;
    }

    private Set<String> techTokens(String compact) {
        Set<String> tokens = new HashSet<>();
        Matcher matcher = TECH_TOKEN.matcher(compact);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    private double bigramJaccard(String left, String right) {
        Set<String> leftGrams = bigrams(left);
        Set<String> rightGrams = bigrams(right);
        if (leftGrams.isEmpty() || rightGrams.isEmpty()) {
            return left.equals(right) ? 1.0 : 0.0;
        }
        Set<String> intersection = new HashSet<>(leftGrams);
        intersection.retainAll(rightGrams);
        Set<String> union = new HashSet<>(leftGrams);
        union.addAll(rightGrams);
        return (double) intersection.size() / union.size();
    }

    private Set<String> bigrams(String compact) {
        Set<String> grams = new HashSet<>();
        if (compact.length() == 1) {
            grams.add(compact);
            return grams;
        }
        for (int i = 0; i + 1 < compact.length(); i++) {
            grams.add(compact.substring(i, i + 2));
        }
        return grams;
    }

    /**
     * 文本规范化（用于重复判定，不改变落库原文）：
     * 全角/不间断空格转半角 → 小写 → 只保留汉字、字母、数字与技术符号（+ # . / -）→ 空白折叠。
     *
     * <p>保留 {@code + # . / -} 是为了不把 C++、C#、.NET、Node.js、A/B 测试等技术写法抹平；
     * 中文标点与常见英文标点被移除，因此"标点差异"不影响重复判定。
     */
    static String normalizeForCompare(String text) {
        if (text == null) {
            return null;
        }
        String kept = text
                .replace('\u3000', ' ')
                .replace('\u00A0', ' ')
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{IsHan}a-z0-9+#./\\-\\s]", "")
                .replaceAll("\\s+", " ")
                .trim();
        return kept.isEmpty() ? null : kept;
    }

}
