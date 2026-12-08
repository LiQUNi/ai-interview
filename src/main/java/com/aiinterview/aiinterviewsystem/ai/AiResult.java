package com.aiinterview.aiinterviewsystem.ai;

import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import lombok.Data;

/**
 * 场景 AI 服务统一返回包装：业务结果 + 本次调用的元数据。
 * 业务层在 AI 输出通过结构与业务校验后，用 {@code call} 元数据记录成功调用日志；
 * 输出业务校验失败时同样可用 {@code call} 元数据记录失败日志（尽力保留模型/Token 信息）。
 */
@Data
public class AiResult<T> {

    /** 场景业务结果（已通过场景 AI 服务的映射与结构校验） */
    private final T content;

    /** 本次 AI 调用的元数据（provider / model / Token） */
    private final AiCallResult call;

    private AiResult(T content, AiCallResult call) {
        this.content = content;
        this.call = call;
    }

    public static <T> AiResult<T> of(T content, AiCallResult call) {
        return new AiResult<>(content, call);
    }

    /** 业务结果 */
    public T content() {
        return content;
    }

    /** 本次调用的元数据 */
    public AiCallResult call() {
        return call;
    }

}
