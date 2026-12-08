package com.aiinterview.aiinterviewsystem.service.interview.skill;

import org.springframework.stereotype.Component;

/**
 * 技能身份解析器（审计 F11-2）：新评分写入边界上的唯一身份判定入口。
 *
 * <p>复用第一组 {@link SkillNameNormalizer}（canonicalize → 空白折叠 → Unicode 小写 →
 * 显式 alias 映射），不新建第二套 Normalizer、不做任何自动推导。
 *
 * <p>本类只负责"能否作为聚合身份"的判定与原因归类：
 * <ul>
 *   <li>原始技能名（{@code rawSkill}）永久保留，不因归一化被改写或截断；</li>
 *   <li>最终身份为 null / 空白 → 无法规范化；</li>
 *   <li>最终身份长度超过 {@link #MAX_IDENTITY_LENGTH} → 超长（保守检查，不做截断）。</li>
 * </ul>
 *
 * <p>长度检查放在 alias 映射与 Unicode 小写转换<b>之后</b>，因为二者都可能改变字符串长度
 * （例如某些字符小写后变为多个码元），只检查原始输入会漏判。
 */
@Component
public class SkillIdentityResolver {

    /**
     * 身份最大长度，与 {@code answer_score.skill_identity} / {@code weak_point.skill_identity}
     * 的 VARCHAR(255) 对齐。使用 {@code String.length()} 是保守口径
     * （补充平面字符按两个 UTF-16 码元计数），宁可排除也不截断。
     */
    public static final int MAX_IDENTITY_LENGTH = 255;

    /** 排除原因：原始技能为空或无法规范化 */
    public static final String REASON_BLANK = "SKILL_BLANK";

    /** 排除原因：归一化后的身份超过列长度 */
    public static final String REASON_TOO_LONG = "SKILL_IDENTITY_TOO_LONG";

    private final SkillNameNormalizer skillNameNormalizer;

    public SkillIdentityResolver(SkillNameNormalizer skillNameNormalizer) {
        this.skillNameNormalizer = skillNameNormalizer;
    }

    /**
     * 解析技能身份。
     *
     * @param rawSkill 原始技能名（可为 null/空白）
     * @return 解析结果：accepted=true 时 identity 非空；否则 exclusionReason 说明原因
     */
    public ResolvedSkillIdentity resolve(String rawSkill) {
        String identity = skillNameNormalizer.identityOf(rawSkill);
        if (identity == null || identity.isBlank()) {
            return new ResolvedSkillIdentity(rawSkill, null, REASON_BLANK);
        }
        if (identity.length() > MAX_IDENTITY_LENGTH) {
            return new ResolvedSkillIdentity(rawSkill, null, REASON_TOO_LONG);
        }
        return new ResolvedSkillIdentity(rawSkill, identity, null);
    }

    /**
     * 解析结果。{@code identity} 为 null 表示不可聚合；{@code exclusionReason} 为结构化 WARN 的原因码。
     */
    public record ResolvedSkillIdentity(String rawSkill, String identity, String exclusionReason) {

        public boolean accepted() {
            return identity != null;
        }

    }

}
