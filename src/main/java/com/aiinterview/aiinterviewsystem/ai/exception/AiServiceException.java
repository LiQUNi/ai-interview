package com.aiinterview.aiinterviewsystem.ai.exception;

/**
 * AI 服务异常：配置缺失、调用失败、超时、空响应、非法结构、校验失败等。
 * 由 GlobalExceptionHandler 统一转换为用户可理解的错误信息。
 *
 * <p>结构化扩展（Phase 4 Task 3）：
 * <ul>
 * <li>{@code errorType}：失败分类（{@link AiErrorType}），供调用日志持久化，不参与消息判断；</li>
 * <li>{@code attempted}：是否已进入 AI 调用尝试——调用尝试开始后的抛出为 true，
 *     调用前的准备失败（如上下文序列化）为 false，后者不记录调用日志；</li>
 * <li>provider / model / Token 元数据：失败时已获取的调用元数据（未知为 null，不伪造）。</li>
 * </ul>
 *
 * <p>既有构造器保持兼容：无 errorType 的异常 attempted 为 false（调用未发起，不记录日志），
 * 其错误响应契约与消息格式完全不变。
 */
public class AiServiceException extends RuntimeException {

    private final AiErrorType errorType;

    private final boolean attempted;

    private String provider;

    private String model;

    private Integer promptTokens;

    private Integer completionTokens;

    private Integer totalTokens;

    public AiServiceException(String message) {
        this(null, false, message, null);
    }

    public AiServiceException(String message, Throwable cause) {
        this(null, false, message, cause);
    }

    public AiServiceException(AiErrorType errorType, String message) {
        this(errorType, true, message, null);
    }

    public AiServiceException(AiErrorType errorType, String message, Throwable cause) {
        this(errorType, true, message, cause);
    }

    /**
     * 调用前被拒绝（未发起真实模型调用）的结构化异常：
     * attempted=false，因此不会写入 {@code ai_call_log}，也不会被计入预算口径 B。
     */
    public static AiServiceException notAttempted(AiErrorType errorType, String message) {
        return new AiServiceException(errorType, false, message, null);
    }

    private AiServiceException(AiErrorType errorType, boolean attempted, String message, Throwable cause) {
        super(message, cause);
        this.errorType = errorType;
        this.attempted = attempted;
    }

    /**
     * 附加失败时可获得的调用元数据（链式调用）。已设置的值不覆盖。
     *
     * @param provider         Provider 标识（deepseek/ollama/mock），未知为 null
     * @param model            模型名称，未知为 null
     * @param promptTokens     输入 Token，未知为 null
     * @param completionTokens 输出 Token，未知为 null
     * @param totalTokens      总 Token，未知为 null
     * @return 本异常实例（链式）
     */
    public AiServiceException withMetadata(String provider, String model,
                                           Integer promptTokens, Integer completionTokens, Integer totalTokens) {
        if (this.provider == null) {
            this.provider = provider;
        }
        if (this.model == null) {
            this.model = model;
        }
        if (this.promptTokens == null) {
            this.promptTokens = promptTokens;
        }
        if (this.completionTokens == null) {
            this.completionTokens = completionTokens;
        }
        if (this.totalTokens == null) {
            this.totalTokens = totalTokens;
        }
        return this;
    }

    /** 失败分类；旧构造器抛出（调用未发起）时为 null */
    public AiErrorType getErrorType() {
        return errorType;
    }

    /** 是否已进入 AI 调用尝试（true 时调用失败应记录失败日志） */
    public boolean isAttempted() {
        return attempted;
    }

    public String getProvider() {
        return provider;
    }

    public String getModel() {
        return model;
    }

    public Integer getPromptTokens() {
        return promptTokens;
    }

    public Integer getCompletionTokens() {
        return completionTokens;
    }

    public Integer getTotalTokens() {
        return totalTokens;
    }

}
