package com.aiinterview.aiinterviewsystem.ai;

/**
 * AI 业务场景枚举（T2-C）：用于真实模型调用边界的预算计数与场景级预算。
 *
 * <p>场景必须由业务调用路径显式传入 {@code AiRequestOptions}，不得从 prompt 文本推断。
 * 枚举名称与 {@code ai_call_log.scene} 的既有取值保持一致，便于 B/C 两组证据逐项核对。
 */
public enum AiScene {

    JD_ANALYSIS,

    RESUME_ANALYSIS,

    QUESTION_GENERATION,

    QUESTION_CONSISTENCY,

    ANSWER_ANALYSIS,

    EVALUATION,

    PRACTICE_GENERATION;

}
