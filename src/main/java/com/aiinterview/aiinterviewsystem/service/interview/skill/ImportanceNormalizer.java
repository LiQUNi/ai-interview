package com.aiinterview.aiinterviewsystem.service.interview.skill;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JD 技能重要程度归一化器。
 *
 * 白名单（依据 {@code AiPrompts} 中 JD 解析 Prompt 的既有约定：重要程度 高/中/低）：
 * <ul>
 *   <li>高 → {@link Importance#HIGH}</li>
 *   <li>中 → {@link Importance#MEDIUM}</li>
 *   <li>低 → {@link Importance#LOW}</li>
 * </ul>
 *
 * 白名单同时接受"基准词 + 显式中文注解"的完整形态（模型实际输出中常见，如"高（核心）"）：
 * 基准词必须是 高/中/低 之一，注解必须是枚举集合之一（核心 / 重要 / 关键 / 一般 / 普通 / 次要 / 辅助），
 * 且<b>整串必须完整匹配</b>该形态——不是 contains 判断，不接受的写法一律按未知值降级。
 * 例如："高（核心）"、"高(核心)"、"中（一般）" 合法；"高优先级"、"很重要"、"3"、"high" 非法。
 *
 * 降级规则（审计 F-06 的修复点）：
 * <ul>
 *   <li>null / 空字符串 / 纯空白 → 中（MEDIUM），并记录 WARN；</li>
 *   <li>白名单外的未知值（如 "高（核心）"、"3"、"high"）→ 中（MEDIUM），并记录 WARN；</li>
 *   <li>已经是白名单内合法值的输入不产生任何告警（避免重复噪声）。</li>
 * </ul>
 *
 * 英文等级默认<b>不</b>支持：项目 Prompt、DTO 与既有测试均只使用中文取值，
 * 引入英文别名会制造无业务依据的等价关系。
 *
 * 归一化必须在 DTO Bean Validation <b>之前</b>执行（见 {@code JdAnalysisAiService}），
 * 避免未知值在进入归一化逻辑前被校验拒绝；读取历史数据时同样经过本归一化器兜底。
 */
@Slf4j
@Component
public class ImportanceNormalizer {

    /**
     * "基准词 + 括号注解"的完整形态：基准词限定 高/中/低，注解限定枚举集合，
     * 整串必须完全匹配（前后不允许出现其他文字）。全角/半角括号均接受。
     */
    private static final Pattern ANNOTATED_LEVEL = Pattern.compile(
            "^(高|中|低)\\s*[（(]\\s*(核心|重要|关键|一般|普通|次要|辅助)\\s*[）)]$");

    /**
     * 归一化结果。
     *
     * @param level          内部枚举等级（未知值已降级为 MEDIUM）
     * @param persistedValue 持久化/展示值（中文原值集合中的值）
     * @param unknown        输入是否为未知值（true 表示发生了降级，即 medium_warn 语义）
     */
    public record Normalized(Importance level, String persistedValue, boolean unknown) {

        public boolean isHigh() {
            return level.isHigh();
        }

    }

    /**
     * 归一化单个技能的 important 值，未知值降级为 medium 并告警。
     *
     * @param skillName 技能名（仅用于告警定位，可为 null）
     * @param raw       原始重要程度（可为 null/空白/未知）
     */
    public Normalized normalize(String skillName, String raw) {
        Importance known = knownLevel(raw);
        if (known != null) {
            return new Normalized(known, known.persistedValue(), false);
        }
        log.warn("未知的 JD 技能重要程度，已按 medium 降级：skill={}, raw={}",
                skillName == null ? "<null>" : skillName,
                raw == null ? "<null>" : "'" + raw + "'");
        return new Normalized(Importance.MEDIUM, Importance.MEDIUM.persistedValue(), true);
    }

    /**
     * 仅取等级（未知值同样降级为 MEDIUM，且告警）。
     */
    public Importance levelOf(String skillName, String raw) {
        return normalize(skillName, raw).level();
    }

    /**
     * 白名单判定：合法值返回对应等级，未知值返回 null（不告警）。
     *
     * 合法输入（整串匹配，非模糊包含）：
     * 1. 基准词：高 / 中 / 低；
     * 2. 基准词 + 括号注解：高（核心）、中(一般)、低（次要）……注解必须来自枚举集合。
     */
    public static Importance knownLevel(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        Importance exact = baseLevel(trimmed);
        if (exact != null) {
            return exact;
        }
        Matcher matcher = ANNOTATED_LEVEL.matcher(trimmed);
        if (matcher.matches()) {
            return baseLevel(matcher.group(1));
        }
        return null;
    }

    private static Importance baseLevel(String token) {
        return switch (token) {
            case "高" -> Importance.HIGH;
            case "中" -> Importance.MEDIUM;
            case "低" -> Importance.LOW;
            default -> null;
        };
    }

    /**
     * 是否为白名单内的合法值。
     */
    public static boolean isKnown(String raw) {
        return knownLevel(raw) != null;
    }

}
