package com.aiinterview.aiinterviewsystem.service.support;

import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

/**
 * 孤儿报告任务恢复：进程重启/崩溃后，report_status 停留在 1（生成中）的任务
 * 不会被任何新请求认领（生成权 CAS 仅 0/3 → 1），必须复位为 3 才能重新生成。
 *
 * 阈值设计：报告生成期间任务不触碰 update_time（仅认领与终态 CAS 时更新），
 * 本地 CPU 推理实测单次生成最大约 4 分钟，恢复阈值 10 分钟显著大于该值——
 * 正常在途任务不会被误复位；误复位的后果有限且可自愈：
 * 任务成功落库时成功 CAS（1 → 2）未命中、事务整体回滚，用户重试即可重新生成。
 *
 * 定时扫描（启动 1 分钟后首次执行，之后每 5 分钟）即为最小恢复方案，
 * 不引入任何分布式任务系统。
 */
@Slf4j
@Component
public class OrphanReportTaskRecovery {

    /** 恢复阈值（分钟）：状态停留在生成中超过该时长视为孤儿任务 */
    static final long ORPHAN_THRESHOLD_MINUTES = 10;

    /** 复位时写入的固定安全摘要（不含任何异常原文） */
    private static final String ORPHAN_RESET_SUMMARY = "报告生成任务中断，请重试";

    private final InterviewSessionMapper interviewSessionMapper;

    private final TransactionTemplate transactionTemplate;

    public OrphanReportTaskRecovery(InterviewSessionMapper interviewSessionMapper,
                                    TransactionTemplate transactionTemplate) {
        this.interviewSessionMapper = interviewSessionMapper;
        this.transactionTemplate = transactionTemplate;
    }

    @Scheduled(fixedDelay = 5 * 60 * 1000L, initialDelay = 60 * 1000L)
    public void recoverOrphanTasks() {
        try {
            LocalDateTime now = LocalDateTime.now();
            Integer recovered = transactionTemplate.execute(statusTx ->
                    interviewSessionMapper.resetOrphanReportTasks(
                            ORPHAN_RESET_SUMMARY, now.minusMinutes(ORPHAN_THRESHOLD_MINUTES), now));
            if (recovered != null && recovered > 0) {
                log.info("孤儿报告任务复位完成，count={}", recovered);
            }
        } catch (RuntimeException e) {
            // 恢复任务自身失败不得影响主流程：只记录服务端错误，下个周期重试
            log.error("孤儿报告任务复位异常", e);
        }
    }

}
