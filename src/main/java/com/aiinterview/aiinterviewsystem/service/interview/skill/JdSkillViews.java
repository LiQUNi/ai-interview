package com.aiinterview.aiinterviewsystem.service.interview.skill;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JD 技能视图的构建与查询工具：JD 技能解析、去重、排序的唯一实现。
 *
 * 去重规则（审计 F-02 / 决策 D-03）：
 * 1. 先归一化技能名称（{@link SkillNameNormalizer}）；
 * 2. 再应用显式别名；
 * 3. 最后按最终身份合并重复技能——重要性取<b>最高</b>，保留<b>首次出现</b>的顺序与原始名称。
 *
 * 展示名称按决策 D-01 处理：始终使用 JD 中的原始名称，归一化只影响内部匹配。
 */
public final class JdSkillViews {

    /** 重要程度降序；同重要程度保持 JD 中的原始顺序（稳定排序）。 */
    private static final Comparator<JdSkillView> BY_IMPORTANCE_THEN_ORDER =
            Comparator.comparingInt((JdSkillView view) -> view.importance().rank()).reversed()
                    .thenComparingInt(JdSkillView::order);

    private JdSkillViews() {
    }

    /**
     * 构建 JD 技能视图（归一化 + 别名 + 去重）。
     *
     * @return 去重后的技能视图，按 JD 原始顺序排列；无技能时返回空列表
     */
    public static List<JdSkillView> from(JdAnalysisResult jdAnalysis,
                                         SkillNameNormalizer nameNormalizer,
                                         ImportanceNormalizer importanceNormalizer) {
        if (jdAnalysis == null || jdAnalysis.getSkills() == null || jdAnalysis.getSkills().isEmpty()) {
            return List.of();
        }
        Map<String, JdSkillView> byIdentity = new LinkedHashMap<>();
        int order = 0;
        for (JdAnalysisResult.JdSkillItem item : jdAnalysis.getSkills()) {
            if (item == null) {
                continue;
            }
            String identity = nameNormalizer.identityOf(item.getName());
            if (identity == null) {
                // 空技能名不是合法技能，直接忽略（DTO 校验已在上游拒绝，此处为防御性兜底）
                continue;
            }
            ImportanceNormalizer.Normalized importance =
                    importanceNormalizer.normalize(item.getName(), item.getImportance());
            JdSkillView existing = byIdentity.get(identity);
            if (existing == null) {
                byIdentity.put(identity, new JdSkillView(
                        item.getName(), identity, importance.level(), importance.unknown(), order++));
                continue;
            }
            // 重复技能：重要性取最高，原始名称与顺序保留首次出现
            if (importance.level().rank() > existing.importance().rank()) {
                byIdentity.put(identity, new JdSkillView(
                        existing.originalName(), identity, importance.level(),
                        importance.unknown(), existing.order()));
            }
        }
        return List.copyOf(byIdentity.values());
    }

    /**
     * 全部技能名称，按重要程度降序（同级别保持 JD 原始顺序）。
     */
    public static List<String> orderedNamesByImportance(List<JdSkillView> skills) {
        return skills.stream()
                .sorted(BY_IMPORTANCE_THEN_ORDER)
                .map(JdSkillView::originalName)
                .toList();
    }

    /**
     * "高"重要程度技能名称，按 JD 原始顺序（唯一参与覆盖统计的集合 H）。
     */
    public static List<String> highSkillNames(List<JdSkillView> skills) {
        return skills.stream()
                .filter(JdSkillView::isHigh)
                .sorted(Comparator.comparingInt(JdSkillView::order))
                .map(JdSkillView::originalName)
                .toList();
    }

    /**
     * 按身份查找技能视图。
     */
    public static JdSkillView findByIdentity(List<JdSkillView> skills, String identity) {
        if (identity == null) {
            return null;
        }
        return skills.stream()
                .filter(view -> identity.equals(view.identity()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 技能名是否属于该 JD 的合法技能（按身份判定）。
     */
    public static boolean containsName(List<JdSkillView> skills, String skillName,
                                       SkillNameNormalizer nameNormalizer) {
        String identity = nameNormalizer.identityOf(skillName);
        return identity != null && findByIdentity(skills, identity) != null;
    }

    /**
     * 把一组技能名归一化为身份集合（保持顺序、去重）。
     */
    public static List<String> identitiesOf(List<String> skillNames, SkillNameNormalizer nameNormalizer) {
        if (skillNames == null) {
            return List.of();
        }
        List<String> identities = new ArrayList<>();
        for (String name : skillNames) {
            String identity = nameNormalizer.identityOf(name);
            if (identity != null && !identities.contains(identity)) {
                identities.add(identity);
            }
        }
        return List.copyOf(identities);
    }

}
