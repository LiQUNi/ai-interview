package com.aiinterview.aiinterviewsystem.mapper;

import com.aiinterview.aiinterviewsystem.entity.User;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface UserMapper extends BaseMapper<User> {

    /**
     * 用户行锁（审计 F11-2 并发协议）：同一用户的报告写入事务必须串行。
     *
     * <p>调用约束（由 {@code SessionReportServiceImpl.persistReport} 保证）：
     * 必须在该事务内作为<b>第一条 SQL</b>执行，且在 {@code LocalDateTime.now()} 与
     * 任何其他业务 SQL 之前；锁持有到事务提交。不同用户使用不同行，互不阻塞。
     *
     * @return 用户ID；用户不存在时返回 null（调用方必须抛异常让事务回滚）
     */
    @Select("SELECT id FROM users WHERE id = #{id} FOR UPDATE")
    Long selectIdForUpdate(@Param("id") Long id);

}
