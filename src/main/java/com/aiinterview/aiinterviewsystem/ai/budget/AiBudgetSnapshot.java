package com.aiinterview.aiinterviewsystem.ai.budget;

import java.util.Map;

/**
 * 单个验收 run 的 AI 调用计数快照（T2-C）。
 *
 * <p>该快照证明的是口径 B：通过预算检查并进入真实模型调用边界的尝试次数。
 * 它不能单独证明口径 D（DeepSeek 服务端实际收到的请求），需要配合服务端 usage 证据。
 *
 * @param runId           验收运行唯一标识
 * @param sceneAttempts   各场景已放行的真实调用尝试数
 * @param sceneLimits     各场景预算上限
 * @param sceneDenied     各场景因预算被拒绝的次数
 * @param globalAttempted 全局已放行的真实调用尝试数
 * @param globalLimit     全局预算上限
 * @param deniedAttempts  因预算被拒绝的总次数
 * @param budgetExhausted 是否发生过预算拒绝
 * @param createdAtMillis 该 run 计数创建时间
 * @param lastAccessMillis 最近一次访问时间
 */
public record AiBudgetSnapshot(
        String runId,
        Map<String, Integer> sceneAttempts,
        Map<String, Integer> sceneLimits,
        Map<String, Integer> sceneDenied,
        int globalAttempted,
        int globalLimit,
        int deniedAttempts,
        boolean budgetExhausted,
        long createdAtMillis,
        long lastAccessMillis) {
}
