package com.aiinterview.aiinterviewsystem.mapper;

import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Mapper
public interface InterviewSessionMapper extends BaseMapper<InterviewSession> {

    /**
     * 状态抢占更新（数据库 CAS）：仅当会话仍处于预期状态 from 时，才迁移到 to。
     * 并发请求通过会话行锁天然串行化，先到者赢得状态迁移，后到者受影响行数为 0。
     *
     * 字段更新语义（与面试流程一致）：
     * - currentSkill 仅非空时更新（FOLLOW_UP / END 保持当前技能不变）；
     * - endTime 仅非空时更新（仅终态 END 写入结束时间，非终态不触碰）。
     *
     * @return 受影响行数：1 表示抢占成功；0 表示状态已被并发请求改变
     */
    @Update("""
            <script>
            UPDATE interview_session
            SET status = #{to},
                update_time = #{updateTime}
                <if test="currentSkill != null">, current_skill = #{currentSkill}</if>
                <if test="endTime != null">, end_time = #{endTime}</if>
            WHERE id = #{id} AND status = #{from}
            </script>
            """)
    int updateStatusIfCurrent(@Param("id") Long id,
                              @Param("from") String from,
                              @Param("to") String to,
                              @Param("currentSkill") String currentSkill,
                              @Param("updateTime") LocalDateTime updateTime,
                              @Param("endTime") LocalDateTime endTime);

    /**
     * 结束会话（数据库 CAS）：任何非终态 → END 的原子迁移（END 是吸收态）。
     * 单条原子 UPDATE，不依赖前置锁；与在途提交/出题的 CAS 通过行锁互斥，
     * 保证 END 一旦提交，后续任何状态迁移 CAS 均失败，杜绝会话从 END 复活。
     *
     * @return 受影响行数：1 表示结束成功；0 表示会话已处于 END
     */
    @Update("""
            UPDATE interview_session
            SET status = 'END',
                end_time = #{updateTime},
                update_time = #{updateTime}
            WHERE id = #{id} AND status <> 'END'
            """)
    int endIfNotEnded(@Param("id") Long id, @Param("updateTime") LocalDateTime updateTime);

    /**
     * 报告生成权抢占（数据库 CAS）：仅 0未生成/3失败 → 1生成中，同时清空旧错误摘要。
     * 2已生成是吸收态（每会话至多一份报告，不支持重新生成）；1 表示已有请求在生成中。
     *
     * @return 受影响行数：1 抢占成功；0 未抢占（生成中/已生成），由调用方分辨具体原因
     */
    @Update("""
            UPDATE interview_session
            SET report_status = 1, report_error_message = NULL, update_time = #{updateTime}
            WHERE id = #{id} AND report_status IN (0, 3)
            """)
    int claimReportGeneration(@Param("id") Long id, @Param("updateTime") LocalDateTime updateTime);

    /**
     * 报告生成成功 CAS：仅 1 → 2，清空错误摘要。
     * 未命中说明状态被并发改变（如人工重置），调用方抛异常让整个报告事务回滚，
     * 不留"已有报告但状态未更新"的半成品。
     *
     * @return 受影响行数：1 成功；0 未命中
     */
    @Update("""
            UPDATE interview_session
            SET report_status = 2, report_error_message = NULL, update_time = #{updateTime}
            WHERE id = #{id} AND report_status = 1
            """)
    int markReportSuccess(@Param("id") Long id, @Param("updateTime") LocalDateTime updateTime);

    /**
     * 报告生成失败 CAS：仅 1 → 3，写入固定安全摘要（不含异常原文）。
     * 未命中说明状态已被并发改变，调用方仅告警不覆盖。
     *
     * @return 受影响行数：1 失败落定；0 未命中
     */
    @Update("""
            UPDATE interview_session
            SET report_status = 3, report_error_message = #{errorMessage}, update_time = #{updateTime}
            WHERE id = #{id} AND report_status = 1
            """)
    int markReportFailed(@Param("id") Long id,
                         @Param("errorMessage") String errorMessage,
                         @Param("updateTime") LocalDateTime updateTime);

    /**
     * 会话总分定向更新：只写 score/update_time，显式不触碰 report_status/report_error_message
     * 等其余列。用于替代 updateById(session)——旧实体可能携带生成权抢占前的 report_status=0，
     * 整行更新会把数据库中的 1 覆盖回 0，导致成功 CAS 恒失败。
     */
    @Update("""
            UPDATE interview_session
            SET score = #{score}, update_time = #{updateTime}
            WHERE id = #{id}
            """)
    int updateScore(@Param("id") Long id,
                    @Param("score") BigDecimal score,
                    @Param("updateTime") LocalDateTime updateTime);

    /**
     * 孤儿报告任务复位（恢复任务用，数据库 CAS）：仅生成中（1）且停留在该状态
     * 超过截止时间的任务 → 3 生成失败 + 固定安全摘要。
     * 生成任务在生成期间不再触碰 update_time，正常在途任务的 update_time 停留在认领时刻；
     * 截止时间取"当前时间 - 恢复阈值"，阈值必须显著大于单次报告生成最大耗时。
     *
     * @return 受影响行数：复位数（可为 0）
     */
    @Update("""
            UPDATE interview_session
            SET report_status = 3, report_error_message = #{errorMessage}, update_time = #{updateTime}
            WHERE report_status = 1 AND update_time < #{cutoff}
            """)
    int resetOrphanReportTasks(@Param("errorMessage") String errorMessage,
                               @Param("cutoff") LocalDateTime cutoff,
                               @Param("updateTime") LocalDateTime updateTime);

}
