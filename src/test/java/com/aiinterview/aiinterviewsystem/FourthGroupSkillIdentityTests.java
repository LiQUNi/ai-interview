package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillIdentityResolver;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 技能身份解析单元测试（审计 F11-2）：
 * 覆盖大小写、前后空格、连续空白、全角空格、NBSP、alias、alias target 长度、
 * Unicode 小写长度变化、超长身份与无法规范化。
 *
 * <p>这些用例锁定"统一写入边界"的身份口径：原始技能永久保留、身份不截断、
 * 长度检查发生在 alias 与小写转换之后。
 */
class FourthGroupSkillIdentityTests {

    private final SkillIdentityResolver resolver = new SkillIdentityResolver(new SkillNameNormalizer());

    @Test
    void caseAndWhitespaceAreNormalized() {
        assertEquals("java", resolver.resolve("JAVA").identity());
        assertEquals("java", resolver.resolve("  Java  ").identity());
        assertEquals("spring boot", resolver.resolve("Spring   Boot").identity());
        // 全角空格 U+3000
        assertEquals("spring boot", resolver.resolve("Spring\u3000Boot").identity());
        // 不换行空格 U+00A0
        assertEquals("spring boot", resolver.resolve("Spring\u00A0Boot").identity());
    }

    @Test
    void explicitAliasIsAppliedWithoutChangingRawSkill() {
        SkillIdentityResolver aliased = new SkillIdentityResolver(
                new SkillNameNormalizer(Map.of("JDK", "Java")));

        SkillIdentityResolver.ResolvedSkillIdentity resolved = aliased.resolve("JDK");

        assertTrue(resolved.accepted());
        assertEquals("java", resolved.identity());
        assertEquals("JDK", resolved.rawSkill(), "原始技能必须永久保留，不被归一化改写");
    }

    @Test
    void aliasTargetLengthIsCheckedAfterMapping() {
        String longTarget = "x".repeat(SkillIdentityResolver.MAX_IDENTITY_LENGTH + 1);
        SkillIdentityResolver aliased = new SkillIdentityResolver(
                new SkillNameNormalizer(Map.of("短别名", longTarget)));

        SkillIdentityResolver.ResolvedSkillIdentity resolved = aliased.resolve("短别名");

        assertFalse(resolved.accepted(), "alias target 超长必须被排除，而不是截断");
        assertEquals(SkillIdentityResolver.REASON_TOO_LONG, resolved.exclusionReason());
        assertNull(resolved.identity());
        assertEquals("短别名", resolved.rawSkill());
    }

    @Test
    void unicodeLowercaseLengthChangeIsCheckedAfterLowercasing() {
        // U+0130（İ）小写后是 i + 组合点（长度 2）：128 个原始字符 → 256 个码元，必须被判定为超长
        String raw = "\u0130".repeat(128);
        assertEquals(128, raw.length());

        SkillIdentityResolver.ResolvedSkillIdentity resolved = resolver.resolve(raw);

        assertFalse(resolved.accepted(), "长度检查必须在 Unicode 小写转换之后，否则会漏判");
        assertEquals(SkillIdentityResolver.REASON_TOO_LONG, resolved.exclusionReason());
    }

    @Test
    void boundaryLengthIsAcceptedAndOverflowIsRejectedWithoutTruncation() {
        String exactly = "a".repeat(SkillIdentityResolver.MAX_IDENTITY_LENGTH);
        assertEquals(exactly, resolver.resolve(exactly).identity());

        String overflow = "a".repeat(SkillIdentityResolver.MAX_IDENTITY_LENGTH + 1);
        SkillIdentityResolver.ResolvedSkillIdentity rejected = resolver.resolve(overflow);
        assertFalse(rejected.accepted());
        assertEquals(SkillIdentityResolver.REASON_TOO_LONG, rejected.exclusionReason());
        assertNull(rejected.identity(), "超长身份不得截断后使用");
        assertEquals(overflow, rejected.rawSkill(), "原始技能保持完整");
    }

    @Test
    void blankOrMissingSkillCannotBeNormalized() {
        for (String raw : new String[]{null, "", "   ", "\u3000", "\u00A0\t "}) {
            SkillIdentityResolver.ResolvedSkillIdentity resolved = resolver.resolve(raw);
            assertFalse(resolved.accepted());
            assertEquals(SkillIdentityResolver.REASON_BLANK, resolved.exclusionReason());
        }
    }

    @Test
    void javaAndJavascriptRemainDifferentIdentities() {
        // 不做 contains 推导：Java ≠ JavaScript（第一组既定口径，本组不得放宽）
        assertFalse(resolver.resolve("Java").identity().equals(resolver.resolve("JavaScript").identity()));
    }

}
