package com.aiinterview.aiinterviewsystem.mapper;

import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface JobDescriptionVersionMapper extends BaseMapper<JobDescriptionVersion> {

    /**
     * 获取解析权（数据库 CAS）：仅 0待解析 / 2解析完成 / 3解析失败 → 1解析中，
     * 同时清空旧错误摘要。并发请求通过行锁天然串行化，先到者赢得解析权，
     * 后到者在解析权释放前必然命中 0 行。
     *
     * @return 受影响行数：1 获取成功；0 该版本已被其他请求抢占解析中
     */
    @Update("""
            UPDATE job_description_version
            SET status = 1,
                error_message = NULL,
                update_time = #{updateTime}
            WHERE id = #{id} AND status IN (0, 2, 3)
            """)
    int claimForAnalysis(@Param("id") Long id, @Param("updateTime") LocalDateTime updateTime);

    /**
     * 标记解析完成（数据库 CAS）：仅 1解析中 → 2解析完成，同时清空错误摘要。
     *
     * @return 受影响行数：1 成功；0 状态已被并发改变（如人工重置），须整体回滚
     */
    @Update("""
            UPDATE job_description_version
            SET status = 2,
                error_message = NULL,
                update_time = #{updateTime}
            WHERE id = #{id} AND status = 1
            """)
    int markAnalysisSuccess(@Param("id") Long id, @Param("updateTime") LocalDateTime updateTime);

    /**
     * 标记解析失败（数据库 CAS）：仅 1解析中 → 3解析失败，写入固定安全摘要。
     *
     * @param errorMessage 固定安全摘要（禁止传入异常原文）
     * @return 受影响行数：1 成功；0 状态已被并发改变
     */
    @Update("""
            UPDATE job_description_version
            SET status = 3,
                error_message = #{errorMessage},
                update_time = #{updateTime}
            WHERE id = #{id} AND status = 1
            """)
    int markAnalysisFailed(@Param("id") Long id, @Param("errorMessage") String errorMessage,
                           @Param("updateTime") LocalDateTime updateTime);

}
