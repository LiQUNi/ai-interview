package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.entity.AiCallLog;

/**
 * AI 调用日志服务：以独立事务（REQUIRES_NEW）持久化调用日志，
 * 与业务事务隔离——业务回滚不影响日志保留；日志写入失败只记服务端告警，
 * 不向调用方抛出异常，不反向破坏业务成功或失败路径。
 */
public interface AiCallLogService {

    /**
     * 记录一次 AI 调用（成功或失败）。
     * 内部负责：errorMessage 截断至 500 字符、独立事务落库、失败吞掉并告警。
     *
     * @param log 调用日志实体（id 由数据库生成；userId/scene/provider/status 及时间字段由调用方填充）
     */
    void record(AiCallLog log);

}
