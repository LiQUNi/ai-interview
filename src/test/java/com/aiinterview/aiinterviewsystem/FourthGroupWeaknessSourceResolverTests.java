package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.service.evaluate.WeaknessSourceResolver;
import org.junit.jupiter.api.Test;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 弱项来源解析器单元测试（审计 F11-1）：
 * 覆盖同弱项去重、跨弱项复用、部分/全部无效剔除、null 输入与异常降级。
 * 这里只验证"ID 是否可信"的纯逻辑；跨用户/跨 session/链路校验由
 * API 级测试用真实数据库中的消息ID 验证（validMessageIds 由业务层给出）。
 */
class FourthGroupWeaknessSourceResolverTests {

    private final WeaknessSourceResolver resolver = new WeaknessSourceResolver();

    private static final Set<Long> VALID_IDS = Set.of(101L, 102L, 103L);

    @Test
    void validSourcesKeepOrderAndDedupeWithinWeakness() {
        List<ComprehensiveEvaluationResult.WeaknessSourceItem> raw = List.of(
                item("原理深度不足", 101L, 101L, 102L, 101L));

        List<WeaknessSourceResolver.ResolvedWeaknessSource> resolved = resolver.resolve(raw, VALID_IDS);

        assertEquals(1, resolved.size());
        assertEquals("原理深度不足", resolved.get(0).weakness());
        assertEquals(List.of(101L, 102L), resolved.get(0).sourceMessageIds(), "同一弱项内部来源ID必须去重且保持首次出现顺序");
    }

    @Test
    void sameSourceMaySupportMultipleWeaknesses() {
        List<ComprehensiveEvaluationResult.WeaknessSourceItem> raw = List.of(
                item("原理深度不足", 101L, 102L),
                item("项目细节不足", 101L, 103L));

        List<WeaknessSourceResolver.ResolvedWeaknessSource> resolved = resolver.resolve(raw, VALID_IDS);

        assertEquals(2, resolved.size(), "一个来源可以关联多个不同弱项，不跨弱项去重");
        assertEquals(List.of(101L, 102L), resolved.get(0).sourceMessageIds());
        assertEquals(List.of(101L, 103L), resolved.get(1).sourceMessageIds());
    }

    @Test
    void partiallyInvalidOnlyInvalidIdsDropped() {
        List<ComprehensiveEvaluationResult.WeaknessSourceItem> raw = List.of(
                item("原理深度不足", 101L, 999L, -1L, 102L));

        List<WeaknessSourceResolver.ResolvedWeaknessSource> resolved = resolver.resolve(raw, VALID_IDS);

        assertEquals(1, resolved.size());
        assertEquals(List.of(101L, 102L), resolved.get(0).sourceMessageIds(), "部分来源无效只剔除无效部分");
    }

    @Test
    void allInvalidSourcesDropTheWeaknessEntryButNotOtherEntries() {
        List<ComprehensiveEvaluationResult.WeaknessSourceItem> raw = List.of(
                item("原理深度不足", 999L, 1000L),
                item("项目细节不足", 103L));

        List<WeaknessSourceResolver.ResolvedWeaknessSource> resolved = resolver.resolve(raw, VALID_IDS);

        assertEquals(1, resolved.size(), "全部来源无效的弱项不保留来源条目，但不影响其他弱项");
        assertEquals("项目细节不足", resolved.get(0).weakness());
    }

    @Test
    void duplicateEntriesForSameWeaknessAreMerged() {
        List<ComprehensiveEvaluationResult.WeaknessSourceItem> raw = List.of(
                item("原理深度不足", 101L),
                item(" 原理深度不足 ", 102L, 101L));

        List<WeaknessSourceResolver.ResolvedWeaknessSource> resolved = resolver.resolve(raw, VALID_IDS);

        assertEquals(1, resolved.size(), "同一弱项文本的多个条目合并为一个");
        assertEquals(List.of(101L, 102L), resolved.get(0).sourceMessageIds());
    }

    @Test
    void blankWeaknessOrMissingIdsAreIgnored() {
        List<ComprehensiveEvaluationResult.WeaknessSourceItem> raw = List.of(
                item(null, 101L),
                item("   ", 101L),
                item("原理深度不足", (Long[]) null));

        assertTrue(resolver.resolve(raw, VALID_IDS).isEmpty());
    }

    @Test
    void nullInputsReturnEmptyList() {
        assertTrue(resolver.resolve(null, VALID_IDS).isEmpty());
        assertTrue(resolver.resolve(List.of(), null).isEmpty());
        assertTrue(resolver.resolve(List.of(item("原理深度不足", 101L)), null).isEmpty(),
                "validMessageIds 为 null 时不得放行任何来源");
    }

    @Test
    void runtimeFailureDegradesToEmptyInsteadOfPropagating() {
        // 故意让迭代抛异常：来源关联失败必须降级为"无来源"，绝不能把异常抛给报告流程
        List<ComprehensiveEvaluationResult.WeaknessSourceItem> exploding = new AbstractList<>() {
            @Override
            public ComprehensiveEvaluationResult.WeaknessSourceItem get(int index) {
                throw new IllegalStateException("simulated resolver failure");
            }

            @Override
            public int size() {
                throw new IllegalStateException("simulated resolver failure");
            }
        };

        assertTrue(resolver.resolve(exploding, VALID_IDS).isEmpty());
    }

    private ComprehensiveEvaluationResult.WeaknessSourceItem item(String weakness, Long... ids) {
        ComprehensiveEvaluationResult.WeaknessSourceItem item =
                new ComprehensiveEvaluationResult.WeaknessSourceItem();
        item.setWeakness(weakness);
        if (ids != null) {
            item.setSourceMessageIds(new ArrayList<>(List.of(ids)));
        }
        return item;
    }

}
