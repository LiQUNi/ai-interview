package com.aiinterview.aiinterviewsystem.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;

/**
 * 测试库防误连守卫（第一组阶段 F）。
 *
 * 背景：修复前 {@code application-test.yaml} 没有独立 datasource，
 * 测试会继承 {@code application.yaml} 的开发库配置（localhost:3306/ai_interview），
 * 而部分并发测试存在真实提交与清理行为，误连开发库会造成数据污染。
 *
 * 本守卫在 Spring 上下文启动期（任何测试方法执行之前）执行：
 * <ol>
 *   <li>校验 {@code test} profile 已激活（否则说明测试配置未生效，直接失败）；</li>
 *   <li>真实取一条数据库连接，执行 {@code SELECT DATABASE()} 读取<b>当前实际连接的库名</b>；</li>
 *   <li>库名不在白名单内立即抛出异常，让整个测试上下文启动失败（fail-fast），
 *       绝不"先跑起来再说"。</li>
 * </ol>
 *
 * 只靠配置文件名字判断隔离是否成功是不可靠的（可能被 local 配置、环境变量或命令行覆盖），
 * 因此这里以数据库自身的回答为准。
 *
 * 白名单可通过 {@code test.database.allowed} 覆盖（逗号分隔，默认 {@code ai_interview_test}）。
 */
@Slf4j
public class DatabaseIsolationGuard implements InitializingBean {

    /** 默认允许的测试库白名单 */
    public static final String DEFAULT_ALLOWED_DATABASE = "ai_interview_test";

    private final DataSource dataSource;

    private final Environment environment;

    public DatabaseIsolationGuard(DataSource dataSource, Environment environment) {
        this.dataSource = dataSource;
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> activeProfiles = Arrays.asList(environment.getActiveProfiles());
        if (!activeProfiles.contains("test")) {
            throw new IllegalStateException(
                    "测试隔离守卫：test profile 未激活（当前 profile=" + activeProfiles + "），"
                            + "测试配置未生效，拒绝启动测试上下文");
        }

        String url = environment.getProperty("spring.datasource.url", "<未配置>");
        String database;
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT DATABASE()")) {
            database = resultSet.next() ? resultSet.getString(1) : null;
        } catch (Exception e) {
            throw new IllegalStateException("测试隔离守卫：无法获取数据库连接，测试已中止。url=" + url, e);
        }

        List<String> allowed = Arrays.stream(
                        environment.getProperty("test.database.allowed", DEFAULT_ALLOWED_DATABASE).split(","))
                .map(String::trim)
                .filter(name -> !name.isEmpty())
                .toList();

        if (database == null || !allowed.contains(database)) {
            throw new IllegalStateException(
                    "测试隔离守卫：当前连接数据库 [" + database + "] 不在测试白名单 " + allowed + " 内，"
                            + "测试已中止。请检查 application-test.yaml 的 spring.datasource.url 是否指向独立测试库。url=" + url);
        }
        log.info("测试隔离守卫通过：当前测试数据库={}，activeProfiles={}", database, activeProfiles);
    }

}
