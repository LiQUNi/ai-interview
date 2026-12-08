package com.aiinterview.aiinterviewsystem.ai.budget;

import org.springframework.core.task.TaskDecorator;
import org.springframework.stereotype.Component;

/**
 * 线程池任务装饰器：把提交线程的验收 runId 传播到报告生成线程（T2-C）。
 *
 * <p>Spring 的 TaskDecorator 在提交线程执行，因此捕获的是发起报告任务的请求线程上下文；
 * 任务线程执行期间使用捕获值，结束后恢复线程原有上下文，线程复用时不会串用上一个任务的 runId。
 * 后台没有 runId 的系统任务保持为 null，不会伪装成某个验收运行。
 */
@Component
public class AiRunContextTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        return AiRunContext.wrap(runnable);
    }

}
