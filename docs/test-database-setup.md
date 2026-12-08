# 测试数据库隔离与执行说明（第一组阶段 F）

## 1. 为什么要隔离

修复前 `src/test/resources/application-test.yaml` 只覆盖了 AI 相关配置，**没有独立 datasource**，
测试会继承 `application.yaml` 的 `localhost:3306/ai_interview`（开发库）。
而 `InterviewConcurrencyApiTests` 等用例存在真实提交（`REQUIRES_NEW`）与清理行为，
误连开发库会直接污染开发数据。

## 2. 隔离方案

| 项 | 值 |
|---|---|
| 测试库 | `ai_interview_test`（MySQL 8.0，与开发库同实例、不同 schema） |
| 配置位置 | `src/test/resources/application-test.yaml` → `spring.datasource.url` |
| 账号密码 | 沿用 `src/main/resources/application-local.yaml`（gitignored），不写入仓库 |
| 激活 profile | surefire 统一设置 `spring.profiles.active=local,test`（见 `pom.xml`） |
| 防误连守卫 | `support/DatabaseIsolationGuard`（启动期 `SELECT DATABASE()` + 白名单校验，不符即 fail-fast） |
| 白名单覆盖 | `test.database.allowed`（逗号分隔，默认 `ai_interview_test`） |

守卫在 Spring 上下文启动期执行，任何 `@SpringBootTest` 都无法绕过：
库名不在白名单 → 抛 `IllegalStateException` → 上下文启动失败 → 测试整体中止，绝不"先跑再说"。

## 3. 初始化测试库（一次性）

```bash
# 1) 建库（utf8mb4 / utf8mb4_0900_ai_ci，与开发库一致）
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS ai_interview_test \
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"

# 2) 复制开发库表结构（只导结构，不导数据）
mysqldump -uroot -p --no-data --skip-add-drop-table --set-gtid-purged=OFF ai_interview \
  | mysql -uroot -p ai_interview_test

# 3) 应用本批次新增的 DDL（幂等，可重复执行；顺序不可调整）
#    必须带 --default-character-set=utf8mb4：否则 Windows 控制台（GBK/cp936）会把中文列注释写成乱码
mysql --default-character-set=utf8mb4 -uroot -p ai_interview_test < docs/v2-first-group-ddl.sql
mysql --default-character-set=utf8mb4 -uroot -p ai_interview_test < docs/v2-fourth-group-ddl.sql
```

> 顺序依赖：第四组的 `session_summary.weakness_sources ... AFTER coverage_summary`
> 必须在第一组之后执行（`coverage_summary` 由第一组新增），否则 ALTER 直接失败；
> 第四组还会删除 v1 基础表的旧索引 `uk_user_active_skill`，因此必须排在 `v1-database-init.sql` 之后。
>
> 也可以改用 `docs/v1-database-init.sql` + `docs/v2-phase4-ddl.sql` + `docs/v2-first-group-ddl.sql`
> + `docs/v2-fourth-group-ddl.sql` 从零构建（Docker 初始化顺序与此一致）：
> 用 `mysqldump --no-data` 复制开发库结构的好处是：与当前开发库的实际结构（含历史手工变更）完全一致。

## 4. 执行顺序（分层）

| 层 | 含义 | 是否依赖数据库 | 执行时机 |
|---|---|---|---|
| U | 纯单元（不启动 Spring） | 否 | 任何时刻 |
| C | 组件/服务层 | 否（本项目的组件测试均为纯单元） | 任何时刻 |
| S | Spring 集成（`@SpringBootTest`，无 MockMvc 断言） | 是 | 隔离验证通过后 |
| E | 端到端 / API 集成（`@SpringBootTest` + MockMvc） | 是 | 隔离验证通过后 |

```bash
# U/C 层（不连库）
./mvnw -o test -Dtest="CoverageAnalyzerTests,DefaultInterviewEndRuleTests,InterviewDecisionMakerTests,\
InterviewContextAssemblerTests,SkillIdentityAndImportanceTests,JdAnalysisImportanceNormalizationTests"

# S/E 层（隔离生效后）
./mvnw -o test
```

## 5. 隔离有效性验证（可复现）

```bash
# 正向：连测试库，守卫通过
./mvnw -o test -Dtest=AuthApiTests
#   期望：Tests run: 7, Failures: 0, Errors: 0

# 负向：把 application-test.yaml 的 url 临时改回 ai_interview，再执行同一命令
#   期望：构建失败，堆栈中出现
#   DatabaseIsolationGuard.afterPropertiesSet(...)
#   且消息为「当前连接数据库 [ai_interview] 不在测试白名单 [ai_interview_test] 内，测试已中止」
```

## 6. 清理策略

- 绝大多数集成测试继承 `BaseFlowTest`（`@Transactional`），用例结束自动回滚；
- `ai_call_log` 由 `REQUIRES_NEW` 独立提交，通过 `AiCallLogTestCleaner` 在 `@AfterEach` 中显式清理；
- 并发测试（`*ConcurrencyApiTests`）真实提交，测试数据以 `System.nanoTime()` 后缀区分用户，可重复执行；
- 需要彻底重置时，直接重建 schema：
  `DROP DATABASE ai_interview_test;` 后按第 3 节重新初始化。
