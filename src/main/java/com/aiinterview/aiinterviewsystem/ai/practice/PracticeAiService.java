package com.aiinterview.aiinterviewsystem.ai.practice;

import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeQuestionsResult;
import com.aiinterview.aiinterviewsystem.ai.practice.dto.PracticeRequestInput;
import com.aiinterview.aiinterviewsystem.ai.practice.prompt.PracticePrompts;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 练习生成 AI 服务：一次调用产出概念/原理/场景三类练习题。
 * 只负责"格式正确"的校验；题型集合完备性与唯一性由编排层的 PracticeValidator 完成。
 * 返回 {@link AiResult}（业务结果 + 调用元数据），供业务层记录调用日志；
 * 结构校验失败抛 {@code STRUCTURE_INVALID} 并携带已获取的调用元数据。
 */
@Service
public class PracticeAiService {

    private final AiProvider aiProvider;

    private final JsonMapper jsonMapper;

    private final Validator validator;

    public PracticeAiService(AiProvider aiProvider,
                             JsonMapper jsonMapper,
                             Validator validator) {
        this.aiProvider = aiProvider;
        this.jsonMapper = jsonMapper;
        this.validator = validator;
    }

    public AiResult<PracticeQuestionsResult> generate(PracticeRequestInput input) {
        String userContent = toJson(input, "练习生成上下文");
        AiCallResult call = aiProvider.callForJson(PracticePrompts.PRACTICE_SYSTEM, userContent,
                AiRequestOptions.of(AiScene.PRACTICE_GENERATION));
        PracticeQuestionsResult result = convert(call);
        validateNoNullElements(result, call);
        validate(result, call);
        normalize(result, call);
        return AiResult.of(result, call);
    }

    private String toJson(Object input, String label) {
        try {
            return jsonMapper.writeValueAsString(input);
        } catch (Exception e) {
            throw new AiServiceException(label + "序列化失败", e);
        }
    }

    private PracticeQuestionsResult convert(AiCallResult call) {
        try {
            PracticeQuestionsResult result =
                    jsonMapper.treeToValue(call.getContent(), PracticeQuestionsResult.class);
            if (result == null) {
                throw structureInvalid("AI练习结果无法解析", null, call);
            }
            return result;
        } catch (AiServiceException e) {
            throw e;
        } catch (Exception e) {
            throw structureInvalid("AI练习结果无法解析为结构化数据", e, call);
        }
    }

    private void validate(PracticeQuestionsResult result, AiCallResult call) {
        Set<ConstraintViolation<PracticeQuestionsResult>> violations = validator.validate(result);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                    .map(ConstraintViolation::getMessage)
                    .findFirst()
                    .orElse("未知原因");
            throw structureInvalid("AI练习结果缺少必要字段：" + message, null, call);
        }
    }

    /**
     * 元素级空值兜底：Bean Validation 对集合中的 null 元素不做拦截，
     * 若不提前检查，后续读取元素属性会抛 NPE 并被归类为 UNEXPECTED。
     * 此处统一转为 STRUCTURE_INVALID，并保留调用元数据。
     */
    private void validateNoNullElements(PracticeQuestionsResult result, AiCallResult call) {
        List<PracticeQuestionsResult.PracticeQuestionItem> questions = result.getQuestions();
        if (questions == null) {
            // 由 Bean Validation 统一处理 questions 缺失/为空
            return;
        }
        for (int i = 0; i < questions.size(); i++) {
            if (questions.get(i) == null) {
                throw structureInvalid("AI练习结果第" + (i + 1) + "题内容为空", null, call);
            }
        }
    }

    private AiServiceException structureInvalid(String message, Throwable cause, AiCallResult call) {
        return new AiServiceException(AiErrorType.STRUCTURE_INVALID, message, cause)
                .withMetadata(call.getProvider(), call.getModel(), call.getPromptTokens(),
                        call.getCompletionTokens(), call.getTotalTokens());
    }

    /**
     * 参考答案要点归一：先过滤 null 与空白元素，再要求至少保留一条有效要点。
     * 过滤后为空视为结构不合格（STRUCTURE_INVALID），不得静默落库空要点；
     * 历史数据不在此修复。
     */
    private void normalize(PracticeQuestionsResult result, AiCallResult call) {
        List<PracticeQuestionsResult.PracticeQuestionItem> questions = result.getQuestions();
        for (int i = 0; i < questions.size(); i++) {
            PracticeQuestionsResult.PracticeQuestionItem item = questions.get(i);
            List<String> points = item.getReferenceAnswerPoints();
            List<String> validPoints = points == null ? List.of()
                    : points.stream()
                            .filter(point -> point != null && !point.isBlank())
                            .toList();
            if (validPoints.isEmpty()) {
                throw structureInvalid("AI练习结果第" + (i + 1) + "题缺少有效参考答案要点", null, call);
            }
            item.setReferenceAnswerPoints(validPoints);
        }
    }

}
