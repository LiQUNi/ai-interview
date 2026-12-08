package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.budget.AiRunContext;
import com.aiinterview.aiinterviewsystem.ai.budget.AiRunContextTaskDecorator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2-C runId 上下文传播测试：同步执行器、异步线程池、线程复用不串用。
 */
class AiRunContextTaskDecoratorTests {

    private ThreadPoolTaskExecutor executor;

    @AfterEach
    void tearDown() {
        AiRunContext.clear();
        if (executor != null) {
            executor.shutdown();
        }
    }

    @Test
    void synchronousExecutor_seesRequestThreadRunId() {
        String runId = UUID.randomUUID().toString();
        AiRunContext.setRunId(runId);
        List<String> observed = new ArrayList<>();

        new SyncTaskExecutor().execute(() -> observed.add(AiRunContext.getRunId()));

        assertEquals(List.of(runId), observed);
        // 同步执行不经过装饰器，请求线程上下文由请求边界自行清理
        AiRunContext.clear();
        assertNull(AiRunContext.getRunId());
    }

    @Test
    void asynchronousExecutor_propagatesRunIdAndClearsAfterTask() throws Exception {
        executor = buildExecutor();
        String runId = UUID.randomUUID().toString();
        AiRunContext.setRunId(runId);
        CountDownLatch done = new CountDownLatch(1);
        List<String> observed = new CopyOnWriteArrayList<>();

        executor.execute(() -> {
            observed.add(AiRunContext.getRunId());
            done.countDown();
        });
        assertTrue(done.await(5, TimeUnit.SECONDS));

        assertEquals(List.of(runId), observed);

        // 线程复用时不得串用上一个任务的 runId：提交线程先清理，再提交无 runId 的系统任务
        AiRunContext.clear();
        CountDownLatch second = new CountDownLatch(1);
        List<String> secondObserved = new CopyOnWriteArrayList<>();
        executor.execute(() -> {
            secondObserved.add(AiRunContext.getRunId());
            second.countDown();
        });
        assertTrue(second.await(5, TimeUnit.SECONDS));
        assertEquals(1, secondObserved.size());
        assertNull(secondObserved.get(0), "无 runId 的后台任务不能被伪造归属");
    }

    @Test
    void concurrentTasks_keepTheirOwnRunId() throws Exception {
        executor = buildExecutor();
        int taskCount = 10;
        CountDownLatch done = new CountDownLatch(taskCount);
        List<String> mismatches = new CopyOnWriteArrayList<>();

        for (int i = 0; i < taskCount; i++) {
            String runId = UUID.randomUUID().toString();
            AiRunContext.setRunId(runId);
            executor.execute(() -> {
                try {
                    if (!runId.equals(AiRunContext.getRunId())) {
                        mismatches.add(runId + " -> " + AiRunContext.getRunId());
                    }
                } finally {
                    done.countDown();
                }
            });
        }
        AiRunContext.clear();

        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertTrue(mismatches.isEmpty(), "所有任务均应持有各自 runId，实际串用：" + mismatches);
    }

    @Test
    void decorator_clearAfterException() throws Exception {
        executor = buildExecutor();
        String runId = UUID.randomUUID().toString();
        AiRunContext.setRunId(runId);
        CountDownLatch done = new CountDownLatch(1);
        List<String> afterFailure = new CopyOnWriteArrayList<>();

        executor.execute(() -> {
            try {
                throw new IllegalStateException("boom");
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(5, TimeUnit.SECONDS));

        // 提交线程清理上下文后，后续系统任务不得继承上一个 runId
        AiRunContext.clear();
        CountDownLatch second = new CountDownLatch(1);
        executor.execute(() -> {
            afterFailure.add(String.valueOf(AiRunContext.getRunId()));
            second.countDown();
        });
        assertTrue(second.await(5, TimeUnit.SECONDS));
        assertEquals(List.of("null"), afterFailure, "异常任务结束后必须清理线程上下文");
    }

    @Test
    void invalidRunIdFormat_rejected() {
        org.junit.jupiter.api.Assertions.assertFalse(AiRunContext.isValidRunId("not-a-uuid"));
        org.junit.jupiter.api.Assertions.assertFalse(AiRunContext.isValidRunId(""));
        assertTrue(AiRunContext.isValidRunId(UUID.randomUUID().toString()));
    }

    private ThreadPoolTaskExecutor buildExecutor() {
        ThreadPoolTaskExecutor taskExecutor = new ThreadPoolTaskExecutor();
        taskExecutor.setCorePoolSize(2);
        taskExecutor.setMaxPoolSize(4);
        taskExecutor.setQueueCapacity(10);
        taskExecutor.setTaskDecorator(new AiRunContextTaskDecorator());
        taskExecutor.initialize();
        return taskExecutor;
    }

}
