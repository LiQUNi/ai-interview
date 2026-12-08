package com.aiinterview.aiinterviewsystem.service.evaluate;

import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 综合评分结果的业务校验器：
 * AI 输出通过 jakarta 格式校验后，由本组件校验与面试记录的对应关系——
 * messageId 集合必须与可评分记录完全一致（不重复、不缺失、不虚构），
 * 并规范化技能表现（技能必须属于本场面试，缺失的补齐、多余的剔除），
 * JD 匹配分统一为五维度中的 jdFit 维度分（后端权威）。
 *
 * 校验失败抛 {@code AiServiceException(BUSINESS_VALIDATION)}：消息与旧
 * IllegalArgumentException 完全一致，HTTP 响应契约不变；新增结构化分类供调用日志记录。
 */
@Component
public class EvaluationValidator {

    private final SkillNameNormalizer skillNameNormalizer;

    public EvaluationValidator(SkillNameNormalizer skillNameNormalizer) {
        this.skillNameNormalizer = skillNameNormalizer;
    }

    /**
     * 校验并规范化 AI 评分结果。
     *
     * @param result      AI 综合评分结果
     * @param expectedIds 本场可评分记录的 ANALYSIS 消息ID集合
     * @param sessionSkills 本场面试出现过的技能集合
     * @return 规范化后的技能表现列表（skill 去重且恰好覆盖 sessionSkills）
     */
    public List<ComprehensiveEvaluationResult.SkillPerformanceItem> validateAndNormalize(
            ComprehensiveEvaluationResult result,
            Set<Long> expectedIds,
            Set<String> sessionSkills) {

        // 1. messageId 集合严格一致：不重复、不缺失、不虚构
        List<Long> actualIds = result.getAnswerScores().stream()
                .map(ComprehensiveEvaluationResult.AnswerScoreItem::getMessageId)
                .toList();
        Set<Long> actualIdSet = new HashSet<>(actualIds);
        if (actualIds.size() != actualIdSet.size()) {
            throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION, "AI评分结果存在重复的messageId");
        }
        if (!actualIdSet.equals(expectedIds)) {
            Set<Long> missing = new HashSet<>(expectedIds);
            missing.removeAll(actualIdSet);
            Set<Long> unknown = new HashSet<>(actualIdSet);
            unknown.removeAll(expectedIds);
            throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION, "AI评分结果与面试记录不一致"
                    + (missing.isEmpty() ? "" : "，缺失：" + missing)
                    + (unknown.isEmpty() ? "" : "，虚构：" + unknown));
        }

        // 2. 分数与置信度范围复核（防御性，jakarta 已校验）
        for (ComprehensiveEvaluationResult.AnswerScoreItem item : result.getAnswerScores()) {
            checkRange(item.getScore(), 1, 10, "单题分");
            checkRange(item.getConfidence(), 0, 1, "置信度");
        }

        // 3. 技能表现规范化：只保留本场技能，缺失的技能补齐默认评语。
        //    技能比对按统一技能身份进行（归一化 + 显式别名），输出一律使用本场会话的展示名，
        //    避免 AI 返回的大小写/别名变体在同一份报告里产生重复技能条目。
        Map<String, String> displayNameByIdentity = new LinkedHashMap<>();
        for (String sessionSkill : sessionSkills) {
            String identity = skillNameNormalizer.identityOf(sessionSkill);
            if (identity != null) {
                displayNameByIdentity.putIfAbsent(identity, sessionSkill);
            }
        }
        Set<String> seenIdentities = new LinkedHashSet<>();
        List<ComprehensiveEvaluationResult.SkillPerformanceItem> normalized = new java.util.ArrayList<>();
        if (result.getSkillPerformance() != null) {
            for (ComprehensiveEvaluationResult.SkillPerformanceItem item : result.getSkillPerformance()) {
                if (item == null) {
                    continue;
                }
                String identity = skillNameNormalizer.identityOf(item.getSkill());
                if (identity == null || !displayNameByIdentity.containsKey(identity)) {
                    continue;
                }
                if (!seenIdentities.add(identity)) {
                    continue;
                }
                item.setSkill(displayNameByIdentity.get(identity));
                normalized.add(item);
            }
        }
        for (Map.Entry<String, String> entry : displayNameByIdentity.entrySet()) {
            if (seenIdentities.contains(entry.getKey())) {
                continue;
            }
            ComprehensiveEvaluationResult.SkillPerformanceItem item =
                    new ComprehensiveEvaluationResult.SkillPerformanceItem();
            item.setSkill(entry.getValue());
            item.setComment("该技能各轮回答表现见单题评分");
            normalized.add(item);
        }
        return normalized;
    }

    private void checkRange(BigDecimal value, int min, int max, String label) {
        if (value == null || value.compareTo(BigDecimal.valueOf(min)) < 0
                || value.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                    "AI评分结果" + label + "超出合法范围：" + value);
        }
    }

}
