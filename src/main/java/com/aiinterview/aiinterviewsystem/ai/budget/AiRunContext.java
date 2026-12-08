package com.aiinterview.aiinterviewsystem.ai.budget;

import java.util.regex.Pattern;

/**
 * 请求线程与后台任务线程之间的验收 runId 上下文（T2-C）。
 *
 * <p>只保存"当前验收运行的唯一标识"，不保存任何身份、授权或业务数据；
 * runId 仅用于预算统计，绝不作为认证/授权依据。
 *
 * <p>线程复用安全：{@link #wrap(Runnable)} 会捕获提交线程的 runId，
 * 在任务线程中设置并在任务结束后恢复该线程原有状态（通常为 null），
 * 避免上一个任务的 runId 泄漏到下一个任务。
 */
public final class AiRunContext {

    private static final ThreadLocal<String> CURRENT_RUN_ID = new ThreadLocal<>();

    private static final Pattern RUN_ID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private AiRunContext() {
    }

    /**
     * 设置当前线程的验收 runId；传入 null 等价于清除。
     */
    public static void setRunId(String runId) {
        if (runId == null || runId.isBlank()) {
            CURRENT_RUN_ID.remove();
        } else {
            CURRENT_RUN_ID.set(runId);
        }
    }

    /**
     * 当前线程的验收 runId；非验收任务为 null。
     */
    public static String getRunId() {
        return CURRENT_RUN_ID.get();
    }

    /**
     * 清除当前线程的 runId（必须在请求/任务结束时调用）。
     */
    public static void clear() {
        CURRENT_RUN_ID.remove();
    }

    /**
     * 捕获当前线程的 runId 并包装任务，供线程池 TaskDecorator 使用。
     */
    public static Runnable wrap(Runnable task) {
        String captured = getRunId();
        return () -> {
            String previous = getRunId();
            try {
                setRunId(captured);
                task.run();
            } finally {
                setRunId(previous);
            }
        };
    }

    /**
     * 判断字符串是否为严格的 UUID 形式（验收 runId 的唯一合法格式）。
     */
    public static boolean isValidRunId(String runId) {
        return runId != null && RUN_ID_PATTERN.matcher(runId).matches();
    }

}
