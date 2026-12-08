package com.aiinterview.aiinterviewsystem.ai.evaluate;

import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.EvaluationRequestInput;
import com.aiinterview.aiinterviewsystem.ai.evaluate.prompt.EvaluationPrompts;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 面试综合评分 AI 服务：一次调用产出逐题评分、五维度评分、技能表现、JD 匹配与总体评价。
 * 只负责"格式正确"的校验（jakarta 约束）；
 * messageId 集合、技能集合、分数范围等业务校验由评估编排层的 EvaluationValidator 完成。
 * 返回 {@link AiResult}（业务结果 + 调用元数据），供业务层记录调用日志；
 * 结构校验失败抛 {@code STRUCTURE_INVALID} 并携带已获取的调用元数据。
 */
@Service
public class InterviewEvaluationAiService {

    /**
     * 整体面试报告生成的输出预算（token）。
     *
     * <p>报告需要一次性产出逐题评分、五维度评分、技能表现与总体评价，
     * 是七类场景中输出最大的一类；缺省输出上限（8192）会导致 JSON 被截断（finishReason=LENGTH）。
     * 该预算只作用于本场景的请求级 options，不改变其他六类场景的调用参数。
     */
    static final int EVALUATION_MAX_TOKENS = 32768;

    private final AiProvider aiProvider;

    private final JsonMapper jsonMapper;

    private final Validator validator;

    public InterviewEvaluationAiService(AiProvider aiProvider,
                                        JsonMapper jsonMapper,
                                        Validator validator) {
        this.aiProvider = aiProvider;
        this.jsonMapper = jsonMapper;
        this.validator = validator;
    }

    public AiResult<ComprehensiveEvaluationResult> evaluate(EvaluationRequestInput input) {
        String userContent = toJson(input, "评分上下文");
        AiCallResult call = aiProvider.callForJson(EvaluationPrompts.EVALUATION_SYSTEM, userContent,
                AiRequestOptions.of(AiScene.EVALUATION, EVALUATION_MAX_TOKENS));
        ComprehensiveEvaluationResult result = convert(call);
        normalizeVerifiability(result);
        validate(result, call);
        normalize(result);
        return AiResult.of(result, call);
    }

    /**
     * projectVerifiability 枚举值的形式规范化（首尾空白 + 大小写），
     * 与回答分析阶段的枚举规范化同一口径。
     *
     * <p>只做形式归一，<b>不</b>放宽取值范围：不在三个合法值内的取值仍由 {@code @Pattern} 拒绝；
     * null / 缺失保持为 null，交给 {@code ProjectAuthenticityPolicy} 按 INSUFFICIENT_MATERIAL 兜底。
     */
    private void normalizeVerifiability(ComprehensiveEvaluationResult result) {
        String raw = result.getProjectVerifiability();
        if (raw == null) {
            return;
        }
        result.setProjectVerifiability(raw.strip().toUpperCase(Locale.ROOT));
    }

    private String toJson(Object input, String label) {
        try {
            return jsonMapper.writeValueAsString(input);
        } catch (Exception e) {
            throw new AiServiceException(label + "序列化失败", e);
        }
    }

    private ComprehensiveEvaluationResult convert(AiCallResult call) {
        try {
            ComprehensiveEvaluationResult result =
                    jsonMapper.treeToValue(call.getContent(), ComprehensiveEvaluationResult.class);
            if (result == null) {
                throw structureInvalid("AI评分结果无法解析", null, call);
            }
            return result;
        } catch (AiServiceException e) {
            throw e;
        } catch (Exception e) {
            throw structureInvalid("AI评分结果无法解析为结构化数据", e, call);
        }
    }

    private void validate(ComprehensiveEvaluationResult result, AiCallResult call) {
        Set<ConstraintViolation<ComprehensiveEvaluationResult>> violations = validator.validate(result);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                    .map(ConstraintViolation::getMessage)
                    .findFirst()
                    .orElse("未知原因");
            throw structureInvalid("AI评分结果缺少必要字段：" + message, null, call);
        }
    }

    private AiServiceException structureInvalid(String message, Throwable cause, AiCallResult call) {
        return new AiServiceException(AiErrorType.STRUCTURE_INVALID, message, cause)
                .withMetadata(call.getProvider(), call.getModel(), call.getPromptTokens(),
                        call.getCompletionTokens(), call.getTotalTokens());
    }

    private void normalize(ComprehensiveEvaluationResult result) {
        if (result.getSkillPerformance() == null) {
            result.setSkillPerformance(List.of());
        }
        result.getAnswerScores().forEach(item -> {
            if (item.getStrengths() == null) {
                item.setStrengths(List.of());
            }
            if (item.getWeaknesses() == null) {
                item.setWeaknesses(List.of());
            }
            if (item.getEvidence() == null) {
                item.setEvidence(List.of());
            }
        });
    }

}
