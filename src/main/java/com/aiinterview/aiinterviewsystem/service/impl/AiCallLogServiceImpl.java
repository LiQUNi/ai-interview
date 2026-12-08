package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.mapper.AiCallLogMapper;
import com.aiinterview.aiinterviewsystem.service.AiCallLogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * AI 调用日志服务实现。
 *
 * 事务边界：REQUIRES_NEW 独立事务——无论调用方是否处于业务事务中，
 * 日志插入都在新事务中执行并独立提交，业务事务回滚不影响日志保留。
 * 该边界由事务传播级别保证，与调用先后顺序无关。
 *
 * 异常边界：日志持久化失败（含截断）一律吞掉并记录服务端告警，
 * 不向调用方抛出异常，避免覆盖原始 AI/业务异常或破坏业务成功路径。
 */
@Slf4j
@Service
public class AiCallLogServiceImpl implements AiCallLogService {

    /** error_message 列宽上限：与 v2-phase4-ddl.sql 保持一致 */
    private static final int ERROR_MESSAGE_MAX_LENGTH = 500;

    private final AiCallLogMapper aiCallLogMapper;

    public AiCallLogServiceImpl(AiCallLogMapper aiCallLogMapper) {
        this.aiCallLogMapper = aiCallLogMapper;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(AiCallLog callLog) {
        try {
            callLog.setErrorMessage(truncate(callLog.getErrorMessage()));
            aiCallLogMapper.insert(callLog);
        } catch (Exception e) {
            // 日志失败只告警不回抛：不覆盖原始业务异常，不使业务成功路径失败
            log.warn("AI调用日志写入失败，已忽略", e);
        }
    }

    /**
     * 防御性截断：null 原样返回；超过上限取前 500 字符。
     * 先做长度判断再 substring，自身不会抛异常；
     * 即便未来出现异常，也会被 record 的统一 catch 吞掉，不会替换原始失败信息。
     */
    private String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= ERROR_MESSAGE_MAX_LENGTH
                ? value
                : value.substring(0, ERROR_MESSAGE_MAX_LENGTH);
    }

}
