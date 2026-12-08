package com.aiinterview.aiinterviewsystem.support;

import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.mapper.AiCallLogMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 测试专用清理组件：删除指定用户的 AI 调用日志行。
 *
 * <p>AI 调用日志由 {@code AiCallLogService} 的 REQUIRES_NEW 独立事务提交，
 * 不随测试的 {@code @Transactional} 回滚；同理，若在 @Transactional 测试的
 * @AfterEach 中直接删除，该删除会参与测试事务并随之回滚而失效。
 * 因此本组件在独立的 REQUIRES_NEW 事务中执行删除，保证清理真实生效。
 */
@Component
public class AiCallLogTestCleaner {

    private final AiCallLogMapper aiCallLogMapper;

    private final PlatformTransactionManager transactionManager;

    public AiCallLogTestCleaner(AiCallLogMapper aiCallLogMapper, PlatformTransactionManager transactionManager) {
        this.aiCallLogMapper = aiCallLogMapper;
        this.transactionManager = transactionManager;
    }

    public void deleteForUser(Long userId) {
        if (userId == null) {
            return;
        }
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.execute(status -> {
            aiCallLogMapper.delete(new LambdaQueryWrapper<AiCallLog>()
                    .eq(AiCallLog::getUserId, userId));
            return null;
        });
    }

}
