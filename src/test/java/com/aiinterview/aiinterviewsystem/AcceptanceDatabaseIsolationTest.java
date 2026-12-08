package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.TestUser;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.TestUserMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段 F 独立验收库隔离验证入口。
 *
 * <p>与常规测试（ai_interview_test，localhost:3306）不同，本测试通过
 * {@code application-acceptance.yaml} 将 datasource 指向独立验收库
 * {@code ai_interview_demo_accept}（宿主机 127.0.0.1:3307，独立 Compose 项目
 * ai-interview-demo-f），并追加进 {@code test.database.allowed} 白名单，
 * 用于证明：DatabaseIsolationGuard 放行白名单内的验收库、应用能对验收库执行
 * 真实写入与查询，且写入不会破坏 legacy 冻结表（answer_score / weak_point）。
 *
 * <p>本测试依赖 3307 的验收 MySQL 容器；容器不在时按 {@link EnabledIf} 跳过，
 * 不影响常规 {@code mvn test}（默认测试库）的绿色状态。
 */
@SpringBootTest
@ActiveProfiles({"test", "acceptance"})
@EnabledIf("acceptanceDatabaseAvailable")
class AcceptanceDatabaseIsolationTest {

    /** 验收库容器的回环端口可达性探测：可达才创建测试上下文 */
    static boolean acceptanceDatabaseAvailable() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 3307), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Autowired
    private DataSource dataSource;

    @Autowired
    private TestUserMapper testUserMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Test
    void connectedDatabaseIsIsolationAcceptanceDatabase() throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT DATABASE()")) {
            assertTrue(resultSet.next(), "应能读到当前数据库名");
            assertEquals("ai_interview_demo_accept", resultSet.getString(1),
                    "测试应连接独立验收库，而不是开发库/其它库");
        }
    }

    @Test
    void writesAndReadsBackIndependentRecord() {
        String marker = "f1-accept-test-" + System.nanoTime();
        TestUser testUser = new TestUser();
        testUser.setName(marker);
        testUserMapper.insert(testUser);

        try {
            assertNotNull(testUser.getId(), "插入后应回填主键");
            TestUser readBack = testUserMapper.selectById(testUser.getId());
            assertNotNull(readBack, "应能按主键读回刚写入的记录");
            assertEquals(marker, readBack.getName(), "写读内容应一致");
        } finally {
            testUserMapper.deleteById(testUser.getId());
        }
    }

    @Test
    void legacyTablesRemainFrozenAcrossWrites() {
        // 验收库为全新初始化，legacy 冻结表 answer_score / weak_point 应为空；
        // 记录写入前的行数，写入一条 test_user 后应保持不变（不触碰 legacy 表）。
        long answerScoreBefore = answerScoreMapper.selectCount(null);
        long weakPointBefore = weakPointMapper.selectCount(null);

        String marker = "f1-accept-test-" + System.nanoTime();
        TestUser testUser = new TestUser();
        testUser.setName(marker);
        testUserMapper.insert(testUser);
        try {
            assertEquals(answerScoreBefore, answerScoreMapper.selectCount(null),
                    "answer_score（legacy 冻结表）行数不应因 test_user 写入而变化");
            assertEquals(weakPointBefore, weakPointMapper.selectCount(null),
                    "weak_point（legacy 冻结表）行数不应因 test_user 写入而变化");
        } finally {
            testUserMapper.deleteById(testUser.getId());
        }
    }

}