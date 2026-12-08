package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetProperties;
import com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetSnapshot;
import com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2-C 预算计数器单元测试：并发安全、场景/全局上限、拒绝语义、生命周期。
 */
class AiCallBudgetServiceTests {

    @Test
    void disabledBudget_neverCountsNorRejects() {
        AiBudgetProperties properties = new AiBudgetProperties();
        properties.setEnabled(false);
        AiCallBudgetService service = new AiCallBudgetService(properties);

        String runId = UUID.randomUUID().toString();
        assertTrue(service.tryAcquire(runId, AiScene.JD_ANALYSIS));
        assertNull(service.snapshot(runId));
    }

    @Test
    void missingRunId_isAllowedButNotCounted() {
        AiBudgetProperties properties = enabledProperties(5, AiScene.JD_ANALYSIS, 1);
        AiCallBudgetService service = new AiCallBudgetService(properties);

        assertTrue(service.tryAcquire(null, AiScene.JD_ANALYSIS));
        assertTrue(service.tryAcquire(" ", AiScene.JD_ANALYSIS));
        assertNull(service.snapshot(null));
    }

    @Test
    void sceneLimit_rejectsAfterLimitWithoutCountingAttempt() {
        AiBudgetProperties properties = enabledProperties(10, AiScene.JD_ANALYSIS, 1);
        AiCallBudgetService service = new AiCallBudgetService(properties);
        String runId = UUID.randomUUID().toString();

        assertTrue(service.tryAcquire(runId, AiScene.JD_ANALYSIS));
        assertFalse(service.tryAcquire(runId, AiScene.JD_ANALYSIS));

        AiBudgetSnapshot snapshot = service.snapshot(runId);
        assertNotNull(snapshot);
        assertEquals(1, snapshot.sceneAttempts().get("JD_ANALYSIS"));
        assertEquals(1, snapshot.sceneDenied().get("JD_ANALYSIS"));
        assertEquals(1, snapshot.globalAttempted());
        assertEquals(1, snapshot.deniedAttempts());
        assertTrue(snapshot.budgetExhausted());
        // 其他场景不受影响
        assertTrue(service.tryAcquire(runId, AiScene.RESUME_ANALYSIS));
    }

    @Test
    void globalLimit_rejectsAcrossScenes() {
        AiBudgetProperties properties = enabledProperties(2, AiScene.JD_ANALYSIS, 5);
        AiCallBudgetService service = new AiCallBudgetService(properties);
        String runId = UUID.randomUUID().toString();

        assertTrue(service.tryAcquire(runId, AiScene.JD_ANALYSIS));
        assertTrue(service.tryAcquire(runId, AiScene.RESUME_ANALYSIS));
        assertFalse(service.tryAcquire(runId, AiScene.QUESTION_GENERATION));

        AiBudgetSnapshot snapshot = service.snapshot(runId);
        assertEquals(2, snapshot.globalAttempted());
        assertEquals(1, snapshot.deniedAttempts());
        assertEquals(0, snapshot.sceneAttempts().get("QUESTION_GENERATION"));
    }

    @Test
    void snapshot_containsAllSceneLimits() {
        AiBudgetProperties properties = enabledProperties(24, AiScene.JD_ANALYSIS, 1);
        AiCallBudgetService service = new AiCallBudgetService(properties);
        String runId = UUID.randomUUID().toString();
        service.tryAcquire(runId, AiScene.EVALUATION);

        AiBudgetSnapshot snapshot = service.snapshot(runId);
        assertEquals(AiScene.values().length, snapshot.sceneLimits().size());
        assertEquals(AiScene.values().length, snapshot.sceneAttempts().size());
        assertEquals(24, snapshot.globalLimit());
        assertEquals(1, snapshot.sceneAttempts().get("EVALUATION"));
        assertFalse(snapshot.budgetExhausted());
    }

    @Test
    void concurrentAcquire_neverExceedsGlobalLimit() throws Exception {
        AiBudgetProperties properties = enabledProperties(5, AiScene.JD_ANALYSIS, 50);
        AiCallBudgetService service = new AiCallBudgetService(properties);
        String runId = UUID.randomUUID().toString();

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    if (service.tryAcquire(runId, AiScene.JD_ANALYSIS)) {
                        allowed.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertEquals(5, allowed.get());
        AiBudgetSnapshot snapshot = service.snapshot(runId);
        assertEquals(5, snapshot.globalAttempted());
        assertEquals(threads - 5, snapshot.deniedAttempts());
    }

    @Test
    void activeRun_isNotEvicted() {
        AiBudgetProperties properties = enabledProperties(10, AiScene.JD_ANALYSIS, 1);
        properties.setRunTtl(Duration.ofHours(1));
        AiCallBudgetService service = new AiCallBudgetService(properties);
        String runId = UUID.randomUUID().toString();
        service.tryAcquire(runId, AiScene.JD_ANALYSIS);

        assertEquals(0, service.evictExpiredRuns());
        assertNotNull(service.snapshot(runId));
    }

    @Test
    void expiredRun_isEvicted() throws Exception {
        AiBudgetProperties properties = enabledProperties(10, AiScene.JD_ANALYSIS, 1);
        properties.setRunTtl(Duration.ofMillis(1));
        AiCallBudgetService service = new AiCallBudgetService(properties);
        String runId = UUID.randomUUID().toString();
        service.tryAcquire(runId, AiScene.JD_ANALYSIS);

        Thread.sleep(10);
        assertEquals(1, service.evictExpiredRuns());
        assertNull(service.snapshot(runId));
    }

    private static AiBudgetProperties enabledProperties(int globalLimit, AiScene scene, int sceneLimit) {
        AiBudgetProperties properties = new AiBudgetProperties();
        properties.setEnabled(true);
        properties.setGlobalLimit(globalLimit);
        properties.getSceneLimits().put(scene, sceneLimit);
        return properties;
    }

}
