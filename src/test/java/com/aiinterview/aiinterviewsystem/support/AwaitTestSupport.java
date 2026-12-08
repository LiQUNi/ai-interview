package com.aiinterview.aiinterviewsystem.support;

import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;

import java.util.function.BooleanSupplier;

/**
 * 异步任务断言等待工具：报告生成改为后台执行后，
 * 非事务性测试需要轮询等待后台任务落定的最终数据库状态（替代 sleep 与无界等待）。
 */
public final class AwaitTestSupport {

    /** 轮询间隔（毫秒） */
    private static final long POLL_INTERVAL_MS = 50;

    private AwaitTestSupport() {
    }

    /**
     * 在超时时间内轮询等待条件满足；超时抛出带描述的 AssertionError。
     */
    public static void awaitTrue(BooleanSupplier condition, long timeoutMillis, String description) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待被中断：" + description, e);
            }
        }
        throw new AssertionError("等待超时（" + timeoutMillis + "ms）：" + description);
    }

    /**
     * 等待会话 report_status 到达期望值（读取真实数据库提交状态）。
     */
    public static void awaitReportStatus(InterviewSessionMapper mapper, Long sessionId,
                                         int expected, long timeoutMillis) {
        awaitTrue(() -> Integer.valueOf(expected).equals(mapper.selectById(sessionId).getReportStatus()),
                timeoutMillis, "session " + sessionId + " report_status → " + expected);
    }

}
