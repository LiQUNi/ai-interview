package com.aiinterview.aiinterviewsystem.service.evaluate;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 弱项来源关联解析器（审计 F11-1）：把 AI 输出的 {@code weaknessSources} 收敛为可信结构。
 *
 * <p><b>来源校验（AI 返回的 ID 一律不可信）</b>——只有同时满足以下条件的 messageId 才会保留：
 * <ol>
 *   <li>属于当前用户；</li>
 *   <li>属于当前 session；</li>
 *   <li>存在有效的 QUESTION → ANSWER → ANALYSIS 链路；</li>
 *   <li>对应 answer_score 确实存在；</li>
 *   <li>answer_score.message_id 与实际来源对应。</li>
 * </ol>
 *
 * <p>上述五条由调用方传入的 {@code validMessageIds} 一次性保证：该集合就是本场
 * {@code EvaluationAssembler.extractScoredAnswers} 产出的 ANALYSIS 消息ID 全集——
 * 会话归属已由入口按"id + 当前用户"校验，链路按严格三元组与技能一致性校验，
 * 且每条都会在报告事务内写入一条 answer_score（message_id 即该ID）。
 * 因此跨用户、跨 session、链路不完整、无评分的来源天然不在集合内，一律剔除，
 * 不需要也不允许再做模糊匹配或二次推导。
 *
 * <p><b>关联规则</b>：
 * <ul>
 *   <li>一个来源可以关联多个不同弱项（去重按弱项分别进行，不跨弱项）；</li>
 *   <li>同一弱项内部来源 ID 去重；</li>
 *   <li>部分来源无效只剔除无效部分；全部无效时该弱项不保留来源条目，
 *       但 AI 综合弱项文本本身保持原样（{@code weaknesses} 不受影响）；</li>
 *   <li>任何异常都不向上抛出：来源关联失败绝不能导致报告失败或阻断报告保存。</li>
 * </ul>
 */
@Slf4j
@Component
public class WeaknessSourceResolver {

    /**
     * 解析后的来源关联：弱项文本 + 已校验且去重的来源消息ID（保持 AI 输出顺序）。
     */
    public record ResolvedWeaknessSource(String weakness, List<Long> sourceMessageIds) {
    }

    /**
     * 解析并校验来源关联。
     *
     * @param rawSources      AI 输出的原始来源条目（可为 null）
     * @param validMessageIds 本场有效三元组对应的 ANALYSIS 消息ID集合（见类注释）
     * @return 可信来源条目；无有效来源时返回空列表，绝不返回 null
     */
    public List<ResolvedWeaknessSource> resolve(
            List<ComprehensiveEvaluationResult.WeaknessSourceItem> rawSources,
            Set<Long> validMessageIds) {
        try {
            if (rawSources == null || rawSources.isEmpty()) {
                return List.of();
            }
            Set<Long> allowed = validMessageIds == null ? Set.of() : validMessageIds;
            // 以弱项文本为键合并重复条目：同一弱项内部来源 ID 去重，不同弱项互不影响
            Map<String, LinkedHashSet<Long>> idsByWeakness = new LinkedHashMap<>();
            for (ComprehensiveEvaluationResult.WeaknessSourceItem item : rawSources) {
                if (item == null || item.getWeakness() == null || item.getWeakness().isBlank()) {
                    continue;
                }
                String weakness = item.getWeakness().trim();
                LinkedHashSet<Long> ids = idsByWeakness.computeIfAbsent(weakness, key -> new LinkedHashSet<>());
                if (item.getSourceMessageIds() == null) {
                    continue;
                }
                for (Long messageId : item.getSourceMessageIds()) {
                    if (messageId != null && allowed.contains(messageId)) {
                        ids.add(messageId);
                    }
                }
            }
            List<ResolvedWeaknessSource> resolved = new ArrayList<>();
            idsByWeakness.forEach((weakness, ids) -> {
                // 全部来源无效：不保留该弱项的来源条目（弱项文本仍由 weaknesses 原样保留）
                if (!ids.isEmpty()) {
                    resolved.add(new ResolvedWeaknessSource(weakness, List.copyOf(ids)));
                }
            });
            return List.copyOf(resolved);
        } catch (RuntimeException e) {
            // 降级为"无来源"：AI 综合弱项保持原样，报告继续保存
            log.warn("弱项来源关联解析失败，已降级为无来源：{}", e.toString());
            return List.of();
        }
    }

}
