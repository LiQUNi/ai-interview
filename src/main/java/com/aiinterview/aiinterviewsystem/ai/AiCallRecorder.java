package com.aiinterview.aiinterviewsystem.ai;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.service.AiCallLogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * AI 调用日志统一记录门面：业务 Service 是唯一记录层，
 * 本组件只负责"组装 {@link AiCallLog} → 交给 {@link AiCallLogService} 独立事务落库"。
 *
 * <p>场景与业务对象词汇表（与 v2-phase4-ddl.sql 注释一致）：
 * JD_ANALYSIS→JD_VERSION、RESUME_ANALYSIS→RESUME、QUESTION_GENERATION/QUESTION_CONSISTENCY/
 * ANSWER_ANALYSIS/EVALUATION→INTERVIEW_SESSION、PRACTICE_GENERATION→WEAK_POINT。
 *
 * <p>{@link #SCENE_QUESTION_CONSISTENCY} 是题目一致性判定的独立场景（决策 D-05）：
 * 与 QUESTION_GENERATION 分开记录，避免"判定调用"被误读成"第三次出题"。
 *
 * <p>任何组装或写入异常都被吞掉并告警：不覆盖原始业务异常，不反向破坏业务成功路径。
 * Provider 字段兜底取当前装配 Provider 的标识（列 NOT NULL，失败行也不得为空）。
 */
@Slf4j
@Component
public class AiCallRecorder {

    public static final String SCENE_JD_ANALYSIS = "JD_ANALYSIS";

    public static final String SCENE_RESUME_ANALYSIS = "RESUME_ANALYSIS";

    public static final String SCENE_QUESTION_GENERATION = "QUESTION_GENERATION";

    /**
     * 题目正文与目标技能一致性判定（AI 兜底路径）。
     * 与 {@link #SCENE_QUESTION_GENERATION} 分开计数：同一轮出题最多 2 次生成 + 2 次判定。
     */
    public static final String SCENE_QUESTION_CONSISTENCY = "QUESTION_CONSISTENCY";

    public static final String SCENE_ANSWER_ANALYSIS = "ANSWER_ANALYSIS";

    public static final String SCENE_EVALUATION = "EVALUATION";

    public static final String SCENE_PRACTICE_GENERATION = "PRACTICE_GENERATION";

    public static final String BUSINESS_TYPE_JD_VERSION = "JD_VERSION";

    public static final String BUSINESS_TYPE_RESUME = "RESUME";

    public static final String BUSINESS_TYPE_INTERVIEW_SESSION = "INTERVIEW_SESSION";

    public static final String BUSINESS_TYPE_WEAK_POINT = "WEAK_POINT";

    private final AiCallLogService aiCallLogService;

    private final AiProvider aiProvider;

    public AiCallRecorder(AiCallLogService aiCallLogService, AiProvider aiProvider) {
        this.aiCallLogService = aiCallLogService;
        this.aiProvider = aiProvider;
    }

    /**
     * 记录一次成功调用（AI 输出已通过结构与业务校验）。
     *
     * @param startTime 调用尝试开始时间（调用前取 {@link LocalDateTime#now()}）
     */
    public void recordSuccess(String scene, Long userId, String businessType, Long businessId,
                              AiCallResult call, LocalDateTime startTime) {
        try {
            AiCallLog entity = base(scene, userId, businessType, businessId, startTime);
            entity.setStatus(AiCallLog.STATUS_SUCCESS);
            applyMetadata(entity, call, null, null);
            aiCallLogService.record(entity);
        } catch (Exception e) {
            log.warn("AI调用成功日志组装或写入失败，已忽略", e);
        }
    }

    /**
     * 记录一次失败调用（结构化 {@link AiServiceException} 路径）。
     * 未进入调用尝试（attempted=false）的异常不记录；元数据优先取异常携带值，
     * 其次回退到 outcome 的调用元数据（业务校验失败时调用已成功返回，元数据可用）。
     */
    public void recordFailure(String scene, Long userId, String businessType, Long businessId,
                              AiServiceException exception, AiResult<?> outcome, LocalDateTime startTime) {
        if (exception == null || !exception.isAttempted()) {
            // 调用未发起（如上下文序列化失败）：不记录 AI 调用日志
            return;
        }
        try {
            AiCallLog entity = base(scene, userId, businessType, businessId, startTime);
            entity.setStatus(AiCallLog.STATUS_FAILURE);
            entity.setErrorType(exception.getErrorType() == null
                    ? AiErrorType.UNEXPECTED.name()
                    : exception.getErrorType().name());
            entity.setErrorMessage(exception.getMessage());
            applyMetadata(entity, null, exception, outcome);
            aiCallLogService.record(entity);
        } catch (Exception e) {
            log.warn("AI调用失败日志组装或写入失败，已忽略", e);
        }
    }

    /**
     * 记录一次失败调用（非 {@link AiServiceException} 的兜底路径，归类 UNEXPECTED）。
     */
    public void recordFailure(String scene, Long userId, String businessType, Long businessId,
                              AiErrorType errorType, Throwable exception, AiResult<?> outcome,
                              LocalDateTime startTime) {
        try {
            AiCallLog entity = base(scene, userId, businessType, businessId, startTime);
            entity.setStatus(AiCallLog.STATUS_FAILURE);
            entity.setErrorType(errorType == null ? AiErrorType.UNEXPECTED.name() : errorType.name());
            entity.setErrorMessage(exception == null ? null : exception.getMessage());
            applyMetadata(entity, null, null, outcome);
            aiCallLogService.record(entity);
        } catch (Exception e) {
            log.warn("AI调用失败日志组装或写入失败，已忽略", e);
        }
    }

    private AiCallLog base(String scene, Long userId, String businessType, Long businessId,
                           LocalDateTime startTime) {
        LocalDateTime now = LocalDateTime.now();
        AiCallLog entity = new AiCallLog();
        entity.setUserId(userId);
        entity.setScene(scene);
        entity.setBusinessType(businessType);
        entity.setBusinessId(businessId);
        entity.setStartTime(startTime);
        entity.setEndTime(now);
        entity.setCreateTime(now);
        return entity;
    }

    /**
     * 元数据合并优先级：成功路径取 call；失败路径异常携带值 > outcome 调用元数据 > 当前 Provider 兜底。
     * Token 未知一律 null，不伪造。
     */
    private void applyMetadata(AiCallLog entity, AiCallResult call,
                               AiServiceException exception, AiResult<?> outcome) {
        AiCallResult fallback = outcome == null ? null : outcome.call();

        String provider = call != null ? call.getProvider() : null;
        String model = call != null ? call.getModel() : null;
        Integer promptTokens = call != null ? call.getPromptTokens() : null;
        Integer completionTokens = call != null ? call.getCompletionTokens() : null;
        Integer totalTokens = call != null ? call.getTotalTokens() : null;

        if (exception != null) {
            provider = provider != null ? provider : exception.getProvider();
            model = model != null ? model : exception.getModel();
            promptTokens = promptTokens != null ? promptTokens : exception.getPromptTokens();
            completionTokens = completionTokens != null ? completionTokens : exception.getCompletionTokens();
            totalTokens = totalTokens != null ? totalTokens : exception.getTotalTokens();
        }
        if (fallback != null) {
            provider = provider != null ? provider : fallback.getProvider();
            model = model != null ? model : fallback.getModel();
            promptTokens = promptTokens != null ? promptTokens : fallback.getPromptTokens();
            completionTokens = completionTokens != null ? completionTokens : fallback.getCompletionTokens();
            totalTokens = totalTokens != null ? totalTokens : fallback.getTotalTokens();
        }
        // provider 列 NOT NULL：兜底取当前装配 Provider 的标识
        entity.setProvider(provider != null ? provider : aiProvider.providerName());
        entity.setModel(model);
        entity.setPromptTokens(promptTokens);
        entity.setCompletionTokens(completionTokens);
        entity.setTotalTokens(totalTokens);
    }

}
