package com.aiinterview.aiinterviewsystem.ai.jd;

import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import com.aiinterview.aiinterviewsystem.ai.prompt.AiPrompts;
import com.aiinterview.aiinterviewsystem.service.interview.skill.ImportanceNormalizer;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * JD AI 解析服务：调用模型 → 映射为结构化对象 → 必要字段校验 → 归一化。
 * 返回 {@link AiResult}（业务结果 + 调用元数据），供业务层记录调用日志；
 * 结构校验失败抛 {@code STRUCTURE_INVALID} 并携带已获取的调用元数据。
 */
@Service
public class JdAnalysisAiService {

    private final AiProvider aiProvider;

    private final JsonMapper jsonMapper;

    private final Validator validator;

    private final ImportanceNormalizer importanceNormalizer;

    public JdAnalysisAiService(AiProvider aiProvider,
                               JsonMapper jsonMapper,
                               Validator validator,
                               ImportanceNormalizer importanceNormalizer) {
        this.aiProvider = aiProvider;
        this.jsonMapper = jsonMapper;
        this.validator = validator;
        this.importanceNormalizer = importanceNormalizer;
    }

    public AiResult<JdAnalysisResult> analyze(String jdTitle, String jdContent) {
        String userContent = "JD 标题：" + jdTitle + "\n\nJD 原文：\n" + jdContent;
        AiCallResult call = aiProvider.callForJson(AiPrompts.JD_ANALYSIS_SYSTEM, userContent,
                AiRequestOptions.of(AiScene.JD_ANALYSIS));
        return AiResult.of(convertAndValidate(call), call);
    }

    private JdAnalysisResult convertAndValidate(AiCallResult call) {
        JdAnalysisResult result;
        try {
            result = jsonMapper.treeToValue(call.getContent(), JdAnalysisResult.class);
        } catch (Exception e) {
            throw structureInvalid("AI返回内容无法映射为JD分析结构", e, call);
        }
        if (result == null) {
            throw structureInvalid("AI返回内容无法映射为JD分析结构", null, call);
        }
        // 重要程度归一化必须先于 Bean Validation：未知值（含 null/空白/白名单外取值）
        // 一律降级为"中"并告警，不能因为校验先执行而被整体拒绝。
        // 该降级只作用于 importance 字段，其余字段的校验规则保持不变。
        normalizeImportance(result);
        try {
            validate(result);
        } catch (AiServiceException e) {
            throw structureInvalid(e.getMessage(), e, call);
        }
        normalize(result);
        return result;
    }

    /**
     * 技能重要程度归一化（写入归一化后的值，保持既有持久化结构：高/中/低）。
     */
    private void normalizeImportance(JdAnalysisResult result) {
        if (result.getSkills() == null) {
            return;
        }
        for (JdAnalysisResult.JdSkillItem item : result.getSkills()) {
            if (item == null) {
                continue;
            }
            ImportanceNormalizer.Normalized normalized =
                    importanceNormalizer.normalize(item.getName(), item.getImportance());
            item.setImportance(normalized.persistedValue());
        }
    }

    private AiServiceException structureInvalid(String message, Throwable cause, AiCallResult call) {
        return new AiServiceException(AiErrorType.STRUCTURE_INVALID, message, cause)
                .withMetadata(call.getProvider(), call.getModel(), call.getPromptTokens(),
                        call.getCompletionTokens(), call.getTotalTokens());
    }

    private void validate(JdAnalysisResult result) {
        Set<ConstraintViolation<JdAnalysisResult>> violations = validator.validate(result);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                    .map(ConstraintViolation::getMessage)
                    .findFirst()
                    .orElse("未知原因");
            throw new AiServiceException("AI解析结果缺少必要字段：" + message);
        }
    }

    private void normalize(JdAnalysisResult result) {
        if (result.getRequirements() == null) {
            result.setRequirements(List.of());
        }
        if (result.getTestDirections() == null) {
            result.setTestDirections(List.of());
        }
    }

}
