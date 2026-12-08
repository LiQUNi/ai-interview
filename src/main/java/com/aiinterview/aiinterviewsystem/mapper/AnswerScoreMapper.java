package com.aiinterview.aiinterviewsystem.mapper;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface AnswerScoreMapper extends BaseMapper<AnswerScore> {

    /**
     * 查询某用户某技能身份的待归属评分：只处理新数据（{@code aggregation_state='PENDING'}），
     * <b>严格按 {@code id ASC}</b> 返回（禁止依赖 create_time 决定先后）。
     *
     * <p>历史 legacy 记录（aggregation_state 为 NULL）永远不会被此查询命中，
     * 因此不参与任何新周期聚合（legacy 全冻结）。
     */
    @Select("""
            SELECT * FROM answer_score
            WHERE user_id = #{userId}
              AND skill_identity = #{skillIdentity}
              AND aggregation_state = 'PENDING'
            ORDER BY id ASC
            """)
    List<AnswerScore> selectPending(@Param("userId") Long userId,
                                    @Param("skillIdentity") String skillIdentity);

    /**
     * PENDING → ASSIGNED 条件更新（单向、不可回退）：
     * 同时校验 user_id 与 skill_identity 一致，且当前状态必须为 PENDING。
     *
     * @return 受影响行数：1 成功；0 表示状态/归属已被改变（调用方必须抛异常回滚事务）
     */
    @Update("""
            UPDATE answer_score
            SET aggregation_state = 'ASSIGNED', weak_point_id = #{weakPointId}
            WHERE id = #{id}
              AND user_id = #{userId}
              AND skill_identity = #{skillIdentity}
              AND aggregation_state = 'PENDING'
            """)
    int assignToWeakPoint(@Param("id") Long id,
                          @Param("userId") Long userId,
                          @Param("skillIdentity") String skillIdentity,
                          @Param("weakPointId") Long weakPointId);

    /**
     * 查询某个周期实际归属的全部评分（id ASC），用于按实际评分集合复算统计。
     */
    @Select("""
            SELECT * FROM answer_score
            WHERE weak_point_id = #{weakPointId}
            ORDER BY id ASC
            """)
    List<AnswerScore> selectByWeakPointId(@Param("weakPointId") Long weakPointId);

}
