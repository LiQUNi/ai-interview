package com.aiinterview.aiinterviewsystem.ai.resume;

import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import com.aiinterview.aiinterviewsystem.ai.prompt.AiPrompts;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 简历 AI 解析服务：调用模型 → 映射为结构化对象 → 必要字段校验 → 归一化。
 * 返回 {@link AiResult}（业务结果 + 调用元数据），供业务层记录调用日志；
 * 结构校验失败抛 {@code STRUCTURE_INVALID} 并携带已获取的调用元数据。
 */
@Service
public class ResumeAnalysisAiService {

    private final AiProvider aiProvider;

    private final JsonMapper jsonMapper;

    private final Validator validator;

    public ResumeAnalysisAiService(AiProvider aiProvider,
                                   JsonMapper jsonMapper,
                                   Validator validator) {
        this.aiProvider = aiProvider;
        this.jsonMapper = jsonMapper;
        this.validator = validator;
    }

    public AiResult<ResumeAnalysisResult> analyze(String resumeContent) {
        AiCallResult call = aiProvider.callForJson(AiPrompts.RESUME_ANALYSIS_SYSTEM, resumeContent,
                AiRequestOptions.of(AiScene.RESUME_ANALYSIS));
        return AiResult.of(convertAndValidate(call), call);
    }

    private ResumeAnalysisResult convertAndValidate(AiCallResult call) {
        ResumeAnalysisResult result;
        try {
            result = jsonMapper.treeToValue(call.getContent(), ResumeAnalysisResult.class);
        } catch (Exception e) {
            throw structureInvalid("AI返回内容无法映射为简历分析结构", e, call);
        }
        if (result == null) {
            throw structureInvalid("AI返回内容无法映射为简历分析结构", null, call);
        }
        try {
            validate(result);
        } catch (AiServiceException e) {
            throw structureInvalid(e.getMessage(), e, call);
        }
        normalize(result);
        return result;
    }

    private AiServiceException structureInvalid(String message, Throwable cause, AiCallResult call) {
        return new AiServiceException(AiErrorType.STRUCTURE_INVALID, message, cause)
                .withMetadata(call.getProvider(), call.getModel(), call.getPromptTokens(),
                        call.getCompletionTokens(), call.getTotalTokens());
    }

    private void validate(ResumeAnalysisResult result) {
        Set<ConstraintViolation<ResumeAnalysisResult>> violations = validator.validate(result);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                    .map(ConstraintViolation::getMessage)
                    .findFirst()
                    .orElse("未知原因");
            throw new AiServiceException("AI解析结果缺少必要字段：" + message);
        }
    }

    private void normalize(ResumeAnalysisResult result) {
        if (result.getExperiences() == null) {
            result.setExperiences(List.of());
        }
        if (result.getProjects() == null) {
            result.setProjects(List.of());
        }
        if (result.getEvidence() == null) {
            result.setEvidence(List.of());
        }
    }

}
