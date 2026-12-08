package com.aiinterview.aiinterviewsystem.service.interview.consistency;

import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 题目正文与目标技能一致性的<b>规则</b>判定器（纯函数，无 AI 调用、无 Spring 依赖）。
 *
 * 判定顺序：
 * <ol>
 *   <li>正文中出现目标技能 → {@link QuestionConsistency#CONSISTENT}；</li>
 *   <li>正文未出现目标技能，但出现了 JD 中<b>其他</b>技能 → {@link QuestionConsistency#INCONSISTENT}
 *       （典型：标签写 Java，正文却在问 MySQL）；</li>
 *   <li>都没有出现 → {@link QuestionConsistency#UNDETERMINED}（交给 AI 判定）。</li>
 * </ol>
 *
 * 匹配口径：
 * - 技能名先经 {@link SkillNameNormalizer} 归一化（大小写、空白、显式别名），与技能身份判定保持一致；
 *   显式别名<b>参与</b>正文匹配：配置 JDK→Java 后，正文写"JDK"等同于在问 Java；
 * - ASCII 技能名要求前后不紧邻 ASCII 字母/数字/下划线，避免 Java 命中 JavaScript；
 * - <b>长名优先并占用正文区间</b>：同一段文字优先归属更长的 JD 技能名，
 *   因此 "Spring Boot 自动装配" 不会被拆出一个 "Spring" 命中（Spring ≠ Spring Boot）；
 * - 中文技能名按子串匹配（中文无词边界，且技能名本身足够具体）。
 *
 * 注意：本判定只看<b>正文</b>，不看题目的 skill 标签——标签由后端强制设置，
 * 不能作为"题目确实考察该技能"的证据（审计 F-06）。
 */
public final class QuestionTextSkillMatcher {

    private QuestionTextSkillMatcher() {
    }

    /**
     * 规则判定题目正文与目标技能的一致性。
     *
     * @param questionText 题目正文（AI 生成的自然语言）
     * @param targetSkill  后端指定的目标技能
     * @param jdSkills     JD 技能视图（用于识别"正文在问别的 JD 技能"）
     * @param normalizer   技能身份归一化器
     */
    public static QuestionConsistency ruleCheck(String questionText,
                                                String targetSkill,
                                                List<JdSkillView> jdSkills,
                                                SkillNameNormalizer normalizer) {
        if (questionText == null || questionText.isBlank()
                || targetSkill == null || targetSkill.isBlank()) {
            return QuestionConsistency.UNDETERMINED;
        }
        String targetIdentity = normalizer.identityOf(targetSkill);
        if (targetIdentity == null) {
            return QuestionConsistency.UNDETERMINED;
        }
        Map<String, String> candidates = candidateNames(targetSkill, targetIdentity, jdSkills);
        List<String> matched = matchedIdentities(questionText, candidates, normalizer);
        if (matched.contains(targetIdentity)) {
            return QuestionConsistency.CONSISTENT;
        }
        return matched.isEmpty() ? QuestionConsistency.UNDETERMINED : QuestionConsistency.INCONSISTENT;
    }

    /**
     * 正文中是否出现了该技能（按技能身份归一化后的边界感知匹配，含显式别名写法）。
     *
     * <p>注意：本方法只知道一个技能，无法做"长名优先"消歧。
     * 判断"题目到底在考什么"必须用 {@link #ruleCheck}（它拿到 JD 技能全集）。
     */
    public static boolean containsSkill(String text, String skill, SkillNameNormalizer normalizer) {
        String identity = normalizer.identityOf(skill);
        if (identity == null) {
            return false;
        }
        return patternFor(identity, normalizer).matcher(text).find();
    }

    /**
     * 诊断辅助：返回正文中命中的第一个 JD 技能名（用于日志与失败信息，不做业务判断）。
     * 与 {@link #ruleCheck} 使用同一套匹配口径（长名优先），避免日志与实际判定不一致。
     */
    public static String firstMatchedSkill(String text, List<JdSkillView> jdSkills,
                                           SkillNameNormalizer normalizer) {
        if (text == null || text.isBlank() || jdSkills == null) {
            return null;
        }
        Map<String, String> candidates = new LinkedHashMap<>();
        for (JdSkillView view : jdSkills) {
            if (view != null) {
                candidates.putIfAbsent(view.identity(), view.originalName());
            }
        }
        List<String> matched = matchedIdentities(text, candidates, normalizer);
        return matched.isEmpty() ? null : candidates.get(matched.get(0));
    }

    /**
     * 候选技能身份 → 展示名（目标技能可能不在 JD 列表中，防御性加入）。
     */
    private static Map<String, String> candidateNames(String targetSkill, String targetIdentity,
                                                      List<JdSkillView> jdSkills) {
        Map<String, String> candidates = new LinkedHashMap<>();
        if (jdSkills != null) {
            for (JdSkillView view : jdSkills) {
                if (view != null) {
                    candidates.putIfAbsent(view.identity(), view.originalName());
                }
            }
        }
        candidates.putIfAbsent(targetIdentity, targetSkill);
        return candidates;
    }

    /**
     * 按"长名优先"扫描正文，返回命中的技能身份（按命中位置顺序）。
     *
     * 实现要点：技能名按长度降序匹配，命中后占用正文区间；后续更短的技能名若与已占用区间重叠则跳过。
     * 这样 "Spring Boot" 会先占用整段文字，"Spring" 就不会在同一位置再命中。
     */
    private static List<String> matchedIdentities(String text, Map<String, String> candidates,
                                                  SkillNameNormalizer normalizer) {
        List<String> identities = new ArrayList<>(candidates.keySet());
        identities.sort(Comparator.comparingInt(String::length).reversed());

        boolean[] consumed = new boolean[text.length()];
        List<String> matched = new ArrayList<>();
        for (String identity : identities) {
            Matcher matcher = patternFor(identity, normalizer).matcher(text);
            while (matcher.find()) {
                if (matcher.end() <= matcher.start()) {
                    continue;
                }
                if (overlaps(consumed, matcher.start(), matcher.end())) {
                    continue;
                }
                for (int i = matcher.start(); i < matcher.end(); i++) {
                    consumed[i] = true;
                }
                matched.add(identity);
            }
        }
        return matched;
    }

    private static boolean overlaps(boolean[] consumed, int start, int end) {
        for (int i = start; i < end; i++) {
            if (consumed[i]) {
                return true;
            }
        }
        return false;
    }

    /**
     * 为技能身份构造匹配正则：身份本身 + 全部显式别名写法，长写法优先。
     */
    private static Pattern patternFor(String identity, SkillNameNormalizer normalizer) {
        List<String> spellings = new ArrayList<>(normalizer.spellingsOf(identity));
        spellings.sort(Comparator.comparingInt(String::length).reversed());
        String alternation = String.join("|", spellings.stream().map(Pattern::quote).toList());
        if (isAsciiWord(identity)) {
            // 前后不得紧邻 ASCII 字母/数字/下划线：Java 不命中 JavaScript、Spring 不命中 SpringBoot
            return Pattern.compile("(?<![a-z0-9_])(?:" + alternation + ")(?![a-z0-9_])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        }
        return Pattern.compile("(?:" + alternation + ")",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static boolean isAsciiWord(String identity) {
        return identity.chars().allMatch(ch -> ch < 128);
    }

}
