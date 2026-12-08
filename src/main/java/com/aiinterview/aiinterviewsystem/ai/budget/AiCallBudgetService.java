package com.aiinterview.aiinterviewsystem.ai.budget;

import com.aiinterview.aiinterviewsystem.ai.AiScene;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 验收 AI 调用预算计数器（T2-C）。
 *
 * <p>统计口径 B：在 {@code DeepSeekAiProvider} 中、紧邻 {@code chatModel.call()} 之前放行的尝试。
 * 特点：
 * <ul>
 *   <li>按 {@code runId + scene} 单调计数，进程内并发安全；</li>
 *   <li>调用前同时检查场景上限与全局上限，任一耗尽即在模型调用之前拒绝；</li>
 *   <li>拒绝也计入 denied，但不会增加 attempted；</li>
 *   <li>非 acceptance（功能关闭）或没有 runId 时不计数、不拒绝，避免影响正常业务与系统任务；</li>
 *   <li>计数按 run 保留至最后一次访问超过 {@code runTtl} 才允许清理，验收运行期间不会被自动清除。</li>
 * </ul>
 *
 * <p>本类不读取 {@code ai_call_log}，也不作为身份认证/授权依据。
 */
@Slf4j
@Service
public class AiCallBudgetService {

    private final AiBudgetProperties properties;

    private final ConcurrentHashMap<String, RunBudget> runs = new ConcurrentHashMap<>();

    public AiCallBudgetService(AiBudgetProperties properties) {
        this.properties = properties;
        if (properties.isEnabled()) {
            validateLimits();
        }
    }

    /**
     * 当前是否启用预算计数与拒绝。
     */
    public boolean isEnabled() {
        return properties.isEnabled();
    }

    /**
     * 调用前预算检查；返回 true 表示已放行并计入 attempted（口径 B）。
     *
     * <p>没有 runId（非验收请求或后台系统任务）时不计数直接放行，避免伪造归属。
     */
    public boolean tryAcquire(String runId, AiScene scene) {
        if (!properties.isEnabled() || runId == null || runId.isBlank() || scene == null) {
            return true;
        }
        RunBudget budget = runs.computeIfAbsent(runId, ignored -> new RunBudget(properties));
        return budget.tryAcquire(scene);
    }

    /**
     * 查询某个 run 的计数快照；不存在返回 null。
     */
    public AiBudgetSnapshot snapshot(String runId) {
        if (runId == null || runId.isBlank()) {
            return null;
        }
        RunBudget budget = runs.get(runId);
        return budget == null ? null : budget.snapshot(runId);
    }

    /**
     * 清理超过 TTL 未访问的 run，防止长期运行内存无限增长。
     *
     * <p>清理条件基于最后一次访问时间，验收运行进行中（持续产生调用）不会被清除。
     *
     * @return 清理的 run 数量
     */
    @Scheduled(fixedDelayString = "${ai.budget.cleanup-interval-ms:600000}")
    public int evictExpiredRuns() {
        long ttlMillis = properties.getRunTtl().toMillis();
        long now = System.currentTimeMillis();
        int removed = 0;
        for (Map.Entry<String, RunBudget> entry : runs.entrySet()) {
            if (now - entry.getValue().lastAccessMillis() > ttlMillis) {
                runs.remove(entry.getKey(), entry.getValue());
                removed++;
            }
        }
        if (removed > 0) {
            log.info("清理过期验收 AI 预算计数：{} 个 run", removed);
        }
        return removed;
    }

    private void validateLimits() {
        if (properties.getGlobalLimit() < 1) {
            throw new IllegalStateException("ai.budget.global-limit 必须大于 0");
        }
        for (AiScene scene : AiScene.values()) {
            if (properties.sceneLimit(scene) < 1) {
                throw new IllegalStateException("ai.budget.scene-limits." + scene.name() + " 必须大于 0");
            }
        }
        if (properties.getRunTtl() == null || properties.getRunTtl().isNegative()
                || properties.getRunTtl().isZero()) {
            throw new IllegalStateException("ai.budget.run-ttl 必须为正值");
        }
    }

    /**
     * 单个 run 的并发安全计数容器。
     */
    private static final class RunBudget {

        private final Map<AiScene, AtomicInteger> attempts = new LinkedHashMap<>();
        private final Map<AiScene, AtomicInteger> denied = new LinkedHashMap<>();
        private final AtomicInteger globalAttempts = new AtomicInteger();
        private final AtomicInteger deniedAttempts = new AtomicInteger();
        private final int globalLimit;
        private final Map<AiScene, Integer> limits = new LinkedHashMap<>();
        private final long createdAtMillis = System.currentTimeMillis();
        private volatile long lastAccessMillis = createdAtMillis;

        private RunBudget(AiBudgetProperties properties) {
            this.globalLimit = properties.getGlobalLimit();
            for (AiScene scene : AiScene.values()) {
                attempts.put(scene, new AtomicInteger());
                denied.put(scene, new AtomicInteger());
                limits.put(scene, properties.sceneLimit(scene));
            }
        }

        private synchronized boolean tryAcquire(AiScene scene) {
            lastAccessMillis = System.currentTimeMillis();
            AtomicInteger sceneAttempts = attempts.get(scene);
            if (globalAttempts.get() >= globalLimit || sceneAttempts.get() >= limits.get(scene)) {
                deniedAttempts.incrementAndGet();
                denied.get(scene).incrementAndGet();
                return false;
            }
            globalAttempts.incrementAndGet();
            sceneAttempts.incrementAndGet();
            return true;
        }

        private long lastAccessMillis() {
            return lastAccessMillis;
        }

        private AiBudgetSnapshot snapshot(String runId) {
            Map<String, Integer> attemptedByScene = new LinkedHashMap<>();
            Map<String, Integer> deniedByScene = new LinkedHashMap<>();
            Map<String, Integer> limitsByScene = new LinkedHashMap<>();
            for (AiScene scene : AiScene.values()) {
                attemptedByScene.put(scene.name(), attempts.get(scene).get());
                deniedByScene.put(scene.name(), denied.get(scene).get());
                limitsByScene.put(scene.name(), limits.get(scene));
            }
            return new AiBudgetSnapshot(runId, attemptedByScene, limitsByScene, deniedByScene,
                    globalAttempts.get(), globalLimit, deniedAttempts.get(),
                    deniedAttempts.get() > 0, createdAtMillis, lastAccessMillis);
        }

    }

}
