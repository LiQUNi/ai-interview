# Docker 部署说明

> 本文档所有命令与配置项均对照仓库根目录 `compose.yaml`、`.env.example`、`Dockerfile`、`frontend/Dockerfile`、`frontend/nginx.conf` 核实（2026-10-16）。
> 若文档与真实配置不一致，以实际文件为准并更新本文。

## 1. 前置要求

- **Docker Desktop**（Windows / macOS）或 **Docker Engine + Docker Compose 插件**（Linux）。三服务编排使用 `depends_on: condition: service_healthy`，需要较新版本的 Compose（随 Docker Desktop / Engine 的 Compose v2 插件提供）。
- 宿主机端口 **8088**（前端）与 **13306**（MySQL 调试口）空闲。后端不映射宿主机端口，宿主 8080 可保留给本地开发模式（见第 10 节）。
- **无需任何 AI API Key**：默认以 Mock 模式启动（`AI_PROVIDER=mock`），不需要 DeepSeek Key 或本地模型服务。
- 首次构建需要访问 Docker Hub 拉取基础镜像（`mysql:8.0`、`maven:3.9-eclipse-temurin-21`、`eclipse-temurin:21-jre-jammy`、`node:20-alpine`、`nginx:1.28-alpine`）。

## 2. 首次启动（默认 Mock 模式）

```bash
# 1. 准备环境变量文件（.env 已被 .gitignore 忽略，不会提交）
cp .env.example .env

# 2. 按需修改 .env（占位值即可完成 Mock 模式启动；见第 3 节变量说明）

# 3. 构建并启动三个服务（首次构建较慢）
docker compose up -d --build

# 4. 查看状态，等待三个服务全部 healthy
docker compose ps
```

三个服务就绪后：

- 前端：<http://127.0.0.1:8088>
- MySQL 调试口：`127.0.0.1:13306`（仅绑定回环地址，后端实际通过 Compose 网络内的 `mysql:3306` 连接，不经宿主机端口）

## 3. 环境变量说明（`.env`）

| 变量 | 用途 | 是否必填 | 说明 |
|---|---|---|---|
| `MYSQL_ROOT_PASSWORD` | MySQL root 密码 | **必填** | 仅容器内部初始化与管理使用，后端不用 root 连接 |
| `MYSQL_USER` | 应用专用数据库账号 | 否（默认 `ai_interview`） | 后端连接使用 |
| `MYSQL_PASSWORD` | 应用账号密码 | **必填** | 后端连接使用 |
| `JWT_SECRET` | JWT 签名密钥（HS256） | **必填** | 至少 32 字节，缺失时后端启动失败（安全快速失败） |
| `AI_PROVIDER` | AI Provider 选择 | 否（默认 `mock`） | `mock` / `deepseek` / `ollama`，见 [ai-configuration.md](./ai-configuration.md) |
| `SPRING_AI_MODEL_CHAT` | Spring AI 模型开关 | 否（默认 `none`） | 必须与 `AI_PROVIDER` 成对：`none`（Mock）/ `deepseek` / `ollama` |
| `DEEPSEEK_API_KEY` | DeepSeek API Key | 仅 `AI_PROVIDER=deepseek` 时 | 其余模式留空即可 |

要点：

- `.env.example` 中全部为占位值，**不能直接作为生产凭据**；生产环境必须更换 JWT 密钥并妥善管理数据库密码。
- 真实凭据只存在于本地 `.env` / 运行时环境变量，**禁止提交仓库或写入镜像**。
- 容器间通信地址（`jdbc:mysql://mysql:3306/...`、`http://backend:8080`）由 compose.yaml 固定写入，与宿主机访问地址（`127.0.0.1:13306`、`127.0.0.1:8088`）是两回事，不需要也不应该通过 `.env` 修改。

## 4. 服务状态与日志

```bash
# 容器与健康状态（healthy = 就绪）
docker compose ps

# 跟踪全部日志（Ctrl+C 退出跟踪，不影响服务）
docker compose logs -f

# 单个服务日志（后 100 行）
docker compose logs --tail 100 backend

# 健康检查详情（含最近一次健康检查结果）
docker inspect --format '{{json .State.Health}}' ai-interview-v2-mysql-1
docker inspect --format '{{json .State.Health}}' ai-interview-v2-backend-1
```

健康检查含义：

- **mysql**：`mysqladmin ping` 成功。官方镜像在初始化脚本执行期间使用临时服务器（skip-networking），ping 不会成功，因此 healthy 即代表"初始化脚本已执行完毕"。
- **backend**：对 Security 放行的真实端点 `GET /auth/login` 任意 HTTP 响应（端口绑定发生在 Spring 启动完成之后）。项目未引入 Actuator，健康检查不依赖虚构端点。

## 5. 停止、重启、更新

```bash
# 停止（保留容器与数据卷）
docker compose stop

# 再次启动
docker compose start

# 重启单个服务
docker compose restart backend

# 停止并删除容器（数据卷保留，数据不丢）
docker compose down

# 重新拉起（复用已有镜像与数据）
docker compose up -d

# 代码/配置变更后重建镜像并重启
docker compose up -d --build
```

## 6. 数据持久化

- MySQL 数据存放在命名卷 **`mysql-data`**（`mysql-data:/var/lib/mysql`）。
- `docker compose stop` / `restart` / `down`（不带 `-v`）均**不会删除**该卷，重启后数据完整保留。
- 不要执行 `docker compose down -v` 或手动删除卷，除非你明确知道这会**永久删除全部业务数据**。

## 7. 数据库初始化机制（重要）

- 初始化脚本通过只读挂载注入：

  ```yaml
  - ./docs/v1-database-init.sql:/docker-entrypoint-initdb.d/01-v1-database-init.sql:ro
  - ./docs/v2-phase4-ddl.sql:/docker-entrypoint-initdb.d/02-v2-phase4-ddl.sql:ro
  - ./docs/v2-first-group-ddl.sql:/docker-entrypoint-initdb.d/03-v2-first-group-ddl.sql:ro
  - ./docs/v2-fourth-group-ddl.sql:/docker-entrypoint-initdb.d/04-v2-fourth-group-ddl.sql:ro
  ```

- MySQL 官方镜像**仅在数据目录为空的首次初始化时**，按文件名顺序执行 `/docker-entrypoint-initdb.d/` 下的 `*.sql`：
  01 建库建表（13 张表）→ 02 Phase 4 DDL（`ai_call_log` + 状态列，幂等预检）→
  03 第一组 DDL（`session_summary.coverage_summary`、`ai_call_log.scene` 注释）→
  04 第四组 DDL（`session_summary.weakness_sources`、`answer_score`/`weak_point` 技能身份与聚合字段、索引/外键/CHECK）。共 14 张表。
- **顺序不可调整**：04 的 `weakness_sources ... AFTER coverage_summary` 依赖 03 新增的列；04 的 `answer_score.skill_identity ... AFTER skill` 与删除旧索引 `uk_user_active_skill` 依赖 01。顺序颠倒会在初始化阶段直接失败。
- **已有数据库卷不会因为修改了初始化 SQL 就自动重新执行脚本**。修改 `docs/*.sql` 后，已存在的卷保持原样；若想让新脚本生效，必须使用全新数据目录（见第 8 节）。

## 8. 需要全新数据库时（有数据丢失风险）

以下操作会**永久删除全部业务数据**，只应在测试环境或确认数据不需要保留时执行，且建议先备份：

```bash
# 完整停止
docker compose down

# 显式删除数据卷（危险：永久删除全部数据）
docker volume rm ai-interview-v2_mysql-data
```

**更安全的替代方案**（验证初始化脚本改动，不动现有数据）：用独立项目名前缀拉起一套隔离实例——其数据卷与现有环境完全隔离，但端口会与正在运行的主实例冲突，需先停止主实例：

   ```bash
   # 1. 停止主实例（只停容器，数据卷不动）
   docker compose stop

   # 2. 用独立项目名拉起隔离测试实例（独立数据卷，初始化脚本重新执行）
   docker compose -p ai-interview-v2-test up -d

   # 3. 验证完成后删除测试项目（仅删除测试卷，不影响主实例数据）
   docker compose -p ai-interview-v2-test down -v

   # 4. 恢复主实例
   docker compose start
   ```

不要为了"重置数据"默认执行删卷；本项目没有提供自动重置数据的命令。

## 9. 端口冲突处理

- 前端端口冲突：修改 `compose.yaml` 中 `frontend.ports` 左侧的 `8088`（如 `"127.0.0.1:18088:80"`），随后通过新端口访问前端。
- MySQL 端口冲突：修改 `mysql.ports` 左侧的 `13306`。容器内 3306 与后端连接不受影响，无需改动其他配置。
- 后端（容器内 8080）默认不映射宿主机端口；如确需直连容器内后端（调试用），可自行在 `backend` 服务追加 `ports: - "127.0.0.1:18080:8080"`，注意不要与本地开发后端（宿主 8080）冲突。前端仍建议统一走 `/api` 同源访问。

## 10. 与本地开发模式的关系

- Compose 后端不占用宿主 8080：本地开发可同时运行 `mvn spring-boot:run -Dspring-boot.run.profiles=local` + `npm run dev`（Vite 代理指向 `http://localhost:8080`）。
- Compose 的 MySQL 调试口为 13306，与宿主机本地 MySQL 的 3306 互不冲突；但两者是两个独立数据库实例，数据不互通。
- 本地开发环境搭建见 `README.md` 的"本地开发方式（不使用 Docker）"。

## 11. 常见问题

| 现象 | 排查方向 |
|---|---|
| `docker compose up -d` 报端口被占用 | 宿主机 8088 / 13306 被占用，按第 9 节修改端口 |
| mysql 一直 starting / unhealthy | `docker compose logs mysql` 查看初始化脚本报错（常见：`.env` 中密码带 shell 特殊字符） |
| backend 启动失败提示 JWT 密钥 | `JWT_SECRET` 缺失或不足 32 字节，检查 `.env` 后重建：`docker compose up -d` |
| 前端页面能打开但接口 502/504 | `docker compose ps` 查看 backend 是否 healthy；`docker compose logs backend` 查看异常 |
| 页面刷新后 404 | 前端镜像的 nginx.conf 已配置 history 路由回退；若复现说明静态资源未更新，重建前端镜像 |
| AI 调用返回"AI服务未配置"类提示 | Mock 模式下属正常前置提示以外的异常时，检查 `AI_PROVIDER` 与 `SPRING_AI_MODEL_CHAT` 是否成对（见 [ai-configuration.md](./ai-configuration.md)） |
| 修改了 `docs/*.sql` 但库里没有变化 | 已有数据卷不会重跑初始化脚本，见第 7、8 节 |
