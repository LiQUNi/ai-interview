package com.aiinterview.aiinterviewsystem.mapper;

import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Mapper
public interface WeakPointMapper extends BaseMapper<WeakPoint> {

    /**
     * 查询某用户某技能身份的"活跃周期"记录：非 CLOSED（ACTIVE / IMPROVING）。
     *
     * <p>新唯一索引 {@code uk_user_active_identity(user_id, active_identity)} 保证最多一条。
     * 只按 {@code skill_identity} 匹配——历史 legacy 记录的 skill_identity 为 NULL，
     * 永远不会命中，从而与新周期并存且互不影响（legacy 全冻结）。
     */
    @Select("""
            SELECT * FROM weak_point
            WHERE user_id = #{userId}
              AND skill_identity = #{skillIdentity}
              AND status <> 'CLOSED'
            ORDER BY id DESC
            LIMIT 1
            """)
    WeakPoint selectActiveByIdentity(@Param("userId") Long userId,
                                     @Param("skillIdentity") String skillIdentity);

    /**
     * 活跃周期统计定向更新（条件更新）：仅当记录仍为非 CLOSED 时生效，
     * 统计值必须由调用方按"该周期实际 ASSIGNED 评分集合 + id ASC"复算后传入。
     *
     * @return 受影响行数：1 成功；0 表示记录已关闭或被并发改变（调用方必须抛异常回滚）
     */
    @Update("""
            UPDATE weak_point
            SET status = #{status},
                low_score_count = #{lowScoreCount},
                high_score_count = #{highScoreCount},
                consecutive_pass_count = #{consecutivePassCount},
                last_score_id = #{lastScoreId},
                last_score_value = #{lastScoreValue},
                evidence_summary = #{evidenceSummary},
                close_time = #{closeTime},
                update_time = #{updateTime}
            WHERE id = #{id} AND status <> 'CLOSED'
            """)
    int updateActivePeriodStats(@Param("id") Long id,
                                @Param("status") String status,
                                @Param("lowScoreCount") int lowScoreCount,
                                @Param("highScoreCount") int highScoreCount,
                                @Param("consecutivePassCount") int consecutivePassCount,
                                @Param("lastScoreId") Long lastScoreId,
                                @Param("lastScoreValue") BigDecimal lastScoreValue,
                                @Param("evidenceSummary") String evidenceSummary,
                                @Param("closeTime") LocalDateTime closeTime,
                                @Param("updateTime") LocalDateTime updateTime);

}
