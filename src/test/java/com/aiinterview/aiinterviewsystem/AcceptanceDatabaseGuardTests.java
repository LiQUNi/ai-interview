package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.config.AcceptanceDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T2-A 验收数据库身份守卫单元测试：全部使用 Mock DataSource，不建立任何真实数据库连接。
 */
class AcceptanceDatabaseGuardTests {

    @Test
    void acceptsRequiredAcceptanceDatabase() throws Exception {
        AcceptanceDatabaseGuard guard = new AcceptanceDatabaseGuard(dataSourceReturning("ai_interview_demo_accept"));

        assertDoesNotThrow(guard::afterPropertiesSet);
    }

    @Test
    void rejectsDevelopmentDatabase() throws Exception {
        AcceptanceDatabaseGuard guard = new AcceptanceDatabaseGuard(dataSourceReturning("ai_interview"));

        IllegalStateException exception = assertThrows(IllegalStateException.class, guard::afterPropertiesSet);
        assertTrue(exception.getMessage().contains("ai_interview"));
        assertTrue(exception.getMessage().contains(AcceptanceDatabaseGuard.REQUIRED_DATABASE));
    }

    @Test
    void rejectsEmptyDatabaseIdentity() throws Exception {
        AcceptanceDatabaseGuard guard = new AcceptanceDatabaseGuard(dataSourceReturning(null));

        IllegalStateException exception = assertThrows(IllegalStateException.class, guard::afterPropertiesSet);
        assertTrue(exception.getMessage().contains("返回空值"));
    }

    @Test
    void rejectsBlankDatabaseIdentity() throws Exception {
        AcceptanceDatabaseGuard guard = new AcceptanceDatabaseGuard(dataSourceReturning("  "));

        assertThrows(IllegalStateException.class, guard::afterPropertiesSet);
    }

    @Test
    void rejectsWhenDataSourceQueryFails() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        SQLException failure = new SQLException("connection refused");
        when(dataSource.getConnection()).thenThrow(failure);

        AcceptanceDatabaseGuard guard = new AcceptanceDatabaseGuard(dataSource);

        IllegalStateException exception = assertThrows(IllegalStateException.class, guard::afterPropertiesSet);
        assertEquals(SQLException.class.getSimpleName(), exception.getCause().getClass().getSimpleName());
    }

    @Test
    void guardBeanIsAbsentWhenAcceptanceProfileIsInactive() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("test");
            context.registerBean(DataSource.class, () -> mock(DataSource.class));
            context.register(AcceptanceDatabaseGuard.class);
            context.refresh();

            assertEquals(0, context.getBeansOfType(AcceptanceDatabaseGuard.class).size());
        }
    }

    private DataSource dataSourceReturning(String database) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet resultSet = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(database != null);
        when(resultSet.getString(1)).thenReturn(database);
        return dataSource;
    }

}
