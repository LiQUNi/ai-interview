package com.aiinterview.aiinterviewsystem.config;

import com.aiinterview.aiinterviewsystem.ai.budget.AiRunContextTaskDecorator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 报告生成后台执行器配置（两 Bean 互斥，同名 reportGenerationExecutor）。
 *
 * ai.report.async=true（缺省）：独立线程池异步执行——HTTP 请求只负责认领任务
 * 并快速返回生成中状态，AI 评分与落库在独立线程完成；
 * ai.report.async=false：同步执行——报告在请求线程内完成（集成测试用，
 * 事务性测试无法观察独立线程的提交，且异步线程会阻塞在测试事务持有的行锁上）。
 *
 * 线程池参数：核心 1 / 最大 2 / 队列 4。本地 Ollama 单实例串行推理场景下
 * 少量排队即可；满载时 AbortPolicy 直接拒绝，由调用方把任务结束为
 * 生成失败（可重试），绝不静默丢弃导致状态永久停留在生成中。
 */
@Configuration
public class ReportGenerationExecutorConfig {

    @Bean(name = "reportGenerationExecutor")
    @ConditionalOnProperty(name = "ai.report.async", havingValue = "false")
    public TaskExecutor syncReportGenerationExecutor() {
        return new SyncTaskExecutor();
    }

    @Bean(name = "reportGenerationExecutor")
    @ConditionalOnProperty(name = "ai.report.async", havingValue = "true", matchIfMissing = true)
    public ThreadPoolTaskExecutor reportGenerationExecutor(AiRunContextTaskDecorator runContextTaskDecorator) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(4);
        executor.setThreadNamePrefix("report-gen-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        // T2-C：把提交线程的验收 runId 传播到报告线程，任务结束后清理，线程复用不串用
        executor.setTaskDecorator(runContextTaskDecorator);
        return executor;
    }

}
