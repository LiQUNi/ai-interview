package com.aiinterview.aiinterviewsystem.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * 验收运行期数据库身份守卫（T2-A）。
 *
 * <p>仅在 {@code acceptance} profile 下注册，其他 profile 完全不受影响。
 * 启动期通过真实 {@link DataSource} 执行 {@code SELECT DATABASE()}，
 * 以数据库自身的回答（而不是 JDBC URL 字符串）确认当前连接的库名。
 *
 * <p>以下任一情况直接抛出异常让上下文启动失败（fail-fast）：
 * <ul>
 *   <li>无法获取连接或执行查询；</li>
 *   <li>数据库名返回空；</li>
 *   <li>数据库名不等于 {@value #REQUIRED_DATABASE}。</li>
 * </ul>
 *
 * <p>失败信息与日志只包含实际库名与异常类型，不输出连接串、用户名或密码。
 * 守卫不提供任何关闭开关：acceptance profile 下必须通过身份校验才能启动。
 */
@Slf4j
@Component
@Profile("acceptance")
public class AcceptanceDatabaseGuard implements InitializingBean {

    /** 验收应用唯一允许连接的数据库名称 */
    public static final String REQUIRED_DATABASE = "ai_interview_demo_accept";

    private final DataSource dataSource;

    public AcceptanceDatabaseGuard(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void afterPropertiesSet() {
        String database = readActualDatabase();
        if (database == null || database.isBlank()) {
            throw new IllegalStateException(
                    "验收数据库身份守卫：SELECT DATABASE() 返回空值，无法证明当前连接的是 "
                            + REQUIRED_DATABASE + "，拒绝启动");
        }
        if (!REQUIRED_DATABASE.equals(database)) {
            throw new IllegalStateException(
                    "验收数据库身份守卫：当前实际连接数据库为 [" + database + "]，"
                            + "验收运行只允许 [" + REQUIRED_DATABASE + "]，拒绝启动");
        }
        log.info("验收数据库身份守卫通过：当前实际数据库={}", database);
    }

    /**
     * 通过真实连接读取当前数据库名；不使用配置字符串推断。
     */
    private String readActualDatabase() {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT DATABASE()")) {
            return resultSet.next() ? resultSet.getString(1) : null;
        } catch (Exception e) {
            throw new IllegalStateException(
                    "验收数据库身份守卫：无法通过 DataSource 读取数据库身份（"
                            + e.getClass().getSimpleName() + "），拒绝启动", e);
        }
    }

}
