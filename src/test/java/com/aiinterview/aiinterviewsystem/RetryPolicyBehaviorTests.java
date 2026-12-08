package com.aiinterview.aiinterviewsystem;

import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Spring 7（本项目 spring-core 7.0.9）{@code core.retry} 语义验证：
 * {@code maxRetries(N)} 表示"首次尝试之外再重试 N 次"，因此总尝试次数为 N+1。
 *
 * <p>该结论用于证明生产配置 {@code spring.ai.retry.max-attempts: 0}
 * 对应单次尝试（不重试），而不是 0 次调用。
 */
class RetryPolicyBehaviorTests {

    private static RetryTemplate templateWithMaxRetries(long maxRetries) {
        return new RetryTemplate(RetryPolicy.builder()
                .maxRetries(maxRetries)
                .includes(TransientAiException.class)
                .delay(Duration.ofMillis(1))
                .multiplier(1.0)
                .maxDelay(Duration.ofMillis(1))
                .build());
    }

    @Test
    void zeroMaxRetries_meansExactlyOneAttempt() {
        int[] attempts = {0};
        try {
            templateWithMaxRetries(0).execute(() -> {
                attempts[0]++;
                throw new TransientAiException("transient");
            });
        } catch (Exception ignored) {
            // 预期：瞬时异常在最后一次尝试后抛出
        }
        assertEquals(1, attempts[0], "maxRetries=0 表示只执行一次，不重试");
    }

    @Test
    void maxRetriesTwo_meansThreeAttempts() {
        int[] attempts = {0};
        try {
            templateWithMaxRetries(2).execute(() -> {
                attempts[0]++;
                throw new TransientAiException("transient");
            });
        } catch (Exception ignored) {
            // 预期：重试耗尽后抛出
        }
        assertEquals(3, attempts[0], "maxRetries=2 表示首次 + 2 次重试 = 3 次尝试");
    }

    @Test
    void exceptionOutsidePolicy_isNotRetried() {
        int[] attempts = {0};
        try {
            templateWithMaxRetries(10).execute(() -> {
                attempts[0]++;
                throw new IllegalStateException("non-retryable");
            });
        } catch (Exception ignored) {
            // 预期：未被 includes 声明的异常直接抛出
        }
        assertEquals(1, attempts[0], "不在重试范围内的异常不得触发重试");
    }
}
