package com.aiinterview.aiinterviewsystem.service.interview.skill;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 技能名称归一化器：技能"身份"的唯一判定入口。
 *
 * 归一化步骤（顺序固定）：
 * 1. trim；
 * 2. 连续空白折叠为单个半角空格（含全角空格与制表符）；
 * 3. 转小写（{@link Locale#ROOT}，避免土耳其语 i 等区域差异）；
 * 4. 应用<b>显式配置</b>的别名表（默认空表，不做任何自动推导）。
 *
 * 明确不做的事（审计 F-02 / F-07 的根因）：
 * - 不使用 contains / startsWith 等模糊包含判断推导技能等价关系，
 *   因此 Java ≠ JavaScript、Spring ≠ Spring Boot、MySQL ≠ SQL Server；
 * - 不做单复数、连字符、版本号等"近似"归并；
 * - 不因为归一化改写用户可见的原始技能名称（原始名由调用方保留，见 {@link JdSkillView}）。
 *
 * 别名表只做<b>单层</b>解析（alias → 目标身份），不做链式推导，避免 A→B→C 的隐式传递。
 */
@Component
public class SkillNameNormalizer {

    /** 默认别名表：空表。技能等价关系必须显式配置，不自动推导。 */
    private static final Map<String, String> EMPTY_ALIASES = Map.of();

    /** 归一化后的别名 → 归一化后的目标身份 */
    private final Map<String, String> aliasIndex;

    public SkillNameNormalizer() {
        this(EMPTY_ALIASES);
    }

    /**
     * @param aliases 显式别名表（键与值均为用户可见技能名，内部会各自归一化后建索引）
     */
    public SkillNameNormalizer(Map<String, String> aliases) {
        Map<String, String> index = new HashMap<>();
        if (aliases != null) {
            aliases.forEach((alias, target) -> {
                String aliasKey = canonicalize(alias);
                String targetKey = canonicalize(target);
                if (aliasKey != null && targetKey != null && !aliasKey.equals(targetKey)) {
                    index.put(aliasKey, targetKey);
                }
            });
        }
        this.aliasIndex = Map.copyOf(index);
    }

    /**
     * 计算技能身份（归一化 + 别名映射）。
     *
     * @return 归一化后的身份；入参为 null 或空白时返回 null（空白不是合法技能）
     */
    public String identityOf(String rawName) {
        String canonical = canonicalize(rawName);
        if (canonical == null) {
            return null;
        }
        return aliasIndex.getOrDefault(canonical, canonical);
    }

    /**
     * 两个技能名是否表示同一技能身份。
     * 任一侧为 null/空白时返回 false（"无技能"不等于任何技能）。
     */
    public boolean sameSkill(String left, String right) {
        String leftIdentity = identityOf(left);
        String rightIdentity = identityOf(right);
        return leftIdentity != null && leftIdentity.equals(rightIdentity);
    }

    /**
     * 基础归一化：trim → 空白折叠 → 小写。不做别名映射。
     *
     * @return 归一化结果；null/空白输入返回 null
     */
    public static String canonicalize(String raw) {
        if (raw == null) {
            return null;
        }
        String collapsed = raw.replace('\u3000', ' ')
                .replace('\u00A0', ' ')
                .trim()
                .replaceAll("\\s+", " ");
        if (collapsed.isEmpty()) {
            return null;
        }
        return collapsed.toLowerCase(Locale.ROOT);
    }

    /**
     * 当前生效的别名表（只读，供诊断与测试断言）。
     */
    public Map<String, String> aliases() {
        return aliasIndex;
    }

    /**
     * 某个技能身份在文本中可能出现的全部写法：身份本身 + 指向它的显式别名。
     *
     * <p>用途：题目正文的一致性判定。配置了 JDK→Java 别名后，正文写"JDK"应当被认作在问 Java；
     * 只按身份字符串匹配会漏掉别名写法，导致合法题目被判成"未提及目标技能"。
     *
     * @return 归一化后的写法集合（不含 null/空白）；身份为 null 时返回空列表
     */
    public List<String> spellingsOf(String identity) {
        if (identity == null) {
            return List.of();
        }
        List<String> spellings = new ArrayList<>();
        spellings.add(identity);
        aliasIndex.forEach((alias, target) -> {
            if (target.equals(identity) && !spellings.contains(alias)) {
                spellings.add(alias);
            }
        });
        return List.copyOf(spellings);
    }

}
