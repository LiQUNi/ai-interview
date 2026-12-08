package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.mapper.AiCallLogMapper;
import com.aiinterview.aiinterviewsystem.service.AiCallLogService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * AI 调用日志持久化集成测试（真实 MySQL，不依赖任何外部 AI 服务）：
 * - 成功/失败记录可存储、Token 未知值存 NULL、错误信息截断；
 * - 独立事务边界用真实事务行为验证（外层回滚后日志仍保留），不依赖注解推断；
 * - 数据库插入失败时 Service 吞掉异常、不产生记录。
 *
 * 注意：本类不使用 @Transactional——REQUIRES_NEW 提交的数据不随测试事务回滚，
 * 且测试事务的 REPEATABLE_READ 快照读不到已独立提交的行。
 * 数据隔离方式：每个测试使用唯一合成负 user_id（与真实用户主键不可能冲突，
 * 无物理外键、无需真实用户行），@AfterEach 只按该 user_id 删除本任务产生的日志行。
 */
@SpringBootTest
class AiCallLogPersistenceTests {

    @Autowired
    private AiCallLogService aiCallLogService;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private TransactionTemplate transactionTemplate;

    /** 合成测试用户ID：负数域，与真实用户（正自增ID）不重叠 */
    private Long testUserId;

    @BeforeEach
    void setUp() {
        testUserId = -1_000_000_000L - (System.nanoTime() % 1_000_000L);
    }

    @AfterEach
    void cleanup() {
        // 只清理本任务生成的数据：按本测试的合成 user_id 删除，不触碰任何业务记录
        aiCallLogMapper.delete(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getUserId, testUserId));
    }

    @Test
    void successRecord_persistsAllFields() {
        AiCallLog log = baseLog();
        log.setStatus(AiCallLog.STATUS_SUCCESS);
        log.setModel("deepseek-chat");
        log.setBusinessType("JD_VERSION");
        log.setBusinessId(123456L);
        log.setPromptTokens(100);
        log.setCompletionTokens(200);
        log.setTotalTokens(300);

        aiCallLogService.record(log);

        AiCallLog stored = selectLatest();
        assertEquals(testUserId, stored.getUserId());
        assertEquals("JD_ANALYSIS", stored.getScene());
        assertEquals("deepseek", stored.getProvider());
        assertEquals("deepseek-chat", stored.getModel());
        assertEquals(AiCallLog.STATUS_SUCCESS, stored.getStatus());
        assertEquals("JD_VERSION", stored.getBusinessType());
        assertEquals(123456L, stored.getBusinessId());
        assertEquals(100, stored.getPromptTokens());
        assertEquals(200, stored.getCompletionTokens());
        assertEquals(300, stored.getTotalTokens());
        assertEquals(log.getStartTime(), stored.getStartTime());
        assertEquals(log.getEndTime(), stored.getEndTime());
        assertNull(stored.getErrorType());
        assertNull(stored.getErrorMessage());
    }

    @Test
    void failureRecord_persistsErrorInfo() {
        AiCallLog log = baseLog();
        log.setStatus(AiCallLog.STATUS_FAILURE);
        log.setErrorType("API_ERROR");
        log.setErrorMessage("AI调用失败：401 Unauthorized");

        aiCallLogService.record(log);

        AiCallLog stored = selectLatest();
        assertEquals(AiCallLog.STATUS_FAILURE, stored.getStatus());
        assertEquals("API_ERROR", stored.getErrorType());
        assertEquals("AI调用失败：401 Unauthorized", stored.getErrorMessage());
    }

    @Test
    void unknownTokens_storedAsNull_notZero() {
        AiCallLog log = baseLog();
        log.setStatus(AiCallLog.STATUS_SUCCESS);

        aiCallLogService.record(log);

        AiCallLog stored = selectLatest();
        assertNull(stored.getPromptTokens(), "未知输入Token应以NULL存储，不以0冒充");
        assertNull(stored.getCompletionTokens(), "未知输出Token应以NULL存储");
        assertNull(stored.getTotalTokens(), "未知总Token应以NULL存储");
    }

    @Test
    void errorMessage_exceedingLimit_isTruncatedTo500() {
        AiCallLog log = baseLog();
        log.setStatus(AiCallLog.STATUS_FAILURE);
        String original = "E".repeat(1000);
        log.setErrorMessage(original);

        aiCallLogService.record(log);

        AiCallLog stored = selectLatest();
        assertEquals(500, stored.getErrorMessage().length(), "错误信息应截断至500字符");
        assertEquals(original.substring(0, 500), stored.getErrorMessage(), "截断后应保留前缀");
    }

    @Test
    void errorMessage_atLimit_storedUnchanged() {
        AiCallLog log = baseLog();
        log.setStatus(AiCallLog.STATUS_FAILURE);
        String atLimit = "E".repeat(500);
        log.setErrorMessage(atLimit);

        aiCallLogService.record(log);

        assertEquals(atLimit, selectLatest().getErrorMessage());
    }

    @Test
    void nullErrorMessage_storedAsNull() {
        AiCallLog log = baseLog();
        log.setStatus(AiCallLog.STATUS_FAILURE);

        aiCallLogService.record(log);

        assertNull(selectLatest().getErrorMessage());
    }

    @Test
    void logSurvivesOuterBusinessTransactionRollback() {
        AiCallLog log = baseLog();
        log.setStatus(AiCallLog.STATUS_SUCCESS);

        // 真实事务行为验证：外层业务事务显式回滚，日志应已在新事务中独立提交
        transactionTemplate.execute(status -> {
            aiCallLogService.record(log);
            status.setRollbackOnly();
            return null;
        });

        Long count = aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getUserId, testUserId));
        assertEquals(1L, count, "外层业务事务回滚后，独立事务写入的调用日志应保留");
    }

    @Test
    void insertFailure_isSwallowedAndWritesNoRow() {
        AiCallLog invalid = baseLog();
        invalid.setStatus(AiCallLog.STATUS_SUCCESS);
        // user_id 列 NOT NULL 且无默认值：MyBatis-Plus 省略 null 列后由数据库拒绝插入
        invalid.setUserId(null);

        assertDoesNotThrow(() -> aiCallLogService.record(invalid),
                "日志持久化失败不应向调用方抛出异常");

        Long nullUserRows = aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLog>()
                .isNull(AiCallLog::getUserId));
        assertEquals(0L, nullUserRows, "插入失败时不应产生任何记录");
    }

    /** 构造一条字段完备的基础日志（userId/scene/provider/status 之外的字段按需覆盖） */
    private AiCallLog baseLog() {
        // DATETIME 列无小数秒（与现有业务表一致），按秒构造保证往返一致
        LocalDateTime now = LocalDateTime.now().withNano(0);
        AiCallLog log = new AiCallLog();
        log.setUserId(testUserId);
        log.setScene("JD_ANALYSIS");
        log.setProvider("deepseek");
        log.setStatus(AiCallLog.STATUS_SUCCESS);
        log.setStartTime(now);
        log.setEndTime(now.plusSeconds(2));
        log.setCreateTime(now.plusSeconds(2));
        return log;
    }

    private AiCallLog selectLatest() {
        return aiCallLogMapper.selectList(new LambdaQueryWrapper<AiCallLog>()
                        .eq(AiCallLog::getUserId, testUserId)
                        .orderByDesc(AiCallLog::getId))
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("测试日志记录不存在"));
    }

}
