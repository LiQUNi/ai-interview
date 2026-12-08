package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.service.support.OrphanReportTaskRecovery;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 孤儿报告任务恢复测试：进程重启/崩溃后停留在生成中（1）的会话
 * 不会被任何新请求认领，必须由恢复任务复位为 3 才能重新生成。
 * 恢复阈值为 10 分钟（大于单次生成最大实测耗时），在途任务不会被误复位。
 */
class OrphanReportTaskRecoveryTests extends BaseFlowTest {

    @Autowired
    private OrphanReportTaskRecovery orphanReportTaskRecovery;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Test
    void recoverOrphanTasks_resetsStaleGeneratingTask() throws Exception {
        String sessionId = createSession();
        InterviewSession stale = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        stale.setReportStatus(1);
        // 状态停留在生成中超过 10 分钟恢复阈值：孤儿任务
        stale.setUpdateTime(LocalDateTime.now().minusMinutes(11));
        interviewSessionMapper.updateById(stale);

        orphanReportTaskRecovery.recoverOrphanTasks();

        InterviewSession after = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(3, after.getReportStatus(), "孤儿任务必须复位为生成失败");
        assertEquals("报告生成任务中断，请重试", after.getReportErrorMessage());
        assertTrue(after.getUpdateTime().isAfter(stale.getUpdateTime()), "复位时间必须更新");
    }

    @Test
    void recoverOrphanTasks_keepsFreshGeneratingTask() throws Exception {
        String sessionId = createSession();
        InterviewSession fresh = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        fresh.setReportStatus(1);
        fresh.setUpdateTime(LocalDateTime.now());
        interviewSessionMapper.updateById(fresh);

        orphanReportTaskRecovery.recoverOrphanTasks();

        InterviewSession after = interviewSessionMapper.selectById(Long.valueOf(sessionId));
        assertEquals(1, after.getReportStatus(), "在途任务（未超过阈值）不得被误复位");
        assertNull(after.getReportErrorMessage());
    }

    @Test
    void recoverOrphanTasks_ignoresTerminalStates() throws Exception {
        String generatedId = createSession();
        InterviewSession generated = interviewSessionMapper.selectById(Long.valueOf(generatedId));
        generated.setReportStatus(2);
        generated.setUpdateTime(LocalDateTime.now().minusMinutes(30));
        interviewSessionMapper.updateById(generated);

        String failedId = createSession();
        InterviewSession failed = interviewSessionMapper.selectById(Long.valueOf(failedId));
        failed.setReportStatus(3);
        failed.setReportErrorMessage("报告生成失败，请稍后重试");
        failed.setUpdateTime(LocalDateTime.now().minusMinutes(30));
        interviewSessionMapper.updateById(failed);

        orphanReportTaskRecovery.recoverOrphanTasks();

        InterviewSession afterGenerated = interviewSessionMapper.selectById(Long.valueOf(generatedId));
        assertEquals(2, afterGenerated.getReportStatus(), "已生成状态不得被复位");
        InterviewSession afterFailed = interviewSessionMapper.selectById(Long.valueOf(failedId));
        assertEquals(3, afterFailed.getReportStatus());
        assertEquals("报告生成失败，请稍后重试", afterFailed.getReportErrorMessage(), "失败摘要不得被覆盖");
    }

}
