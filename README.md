# AI 模拟面试与动态评估平台

基于 **Spring Boot + Spring AI + Vue** 构建的 AI 模拟面试与动态评估平台。

V1 已完成核心业务闭环；V2 在已有业务闭环基础上，将其升级为具备真实工程设计能力的 Java + AI 应用项目：用户体系与数据隔离、AI Provider 多模型抽象（DeepSeek / Ollama / Mock）、简历文件解析、AI 调用记录与任务状态管理、Docker Compose 一键部署。

## 项目介绍
一个以 **Java 后端 + AI 应用开发** 为核心的完整项目：从岗位 JD 与简历输入出发，通过 AI 完成结构化解析，进行自适应模拟面试与动态追问，最终产出可解释的能力评估报告、薄弱点分析与针对性练习。项目目标不是做一个简单 AI Chatbot，而是体现真实后端工程能力与 AI 应用集成的完整业务闭环。

工程化亮点：

- **Java 后端工程**：严格分层（Controller → Service → Mapper）、统一返回与全局异常处理、状态机 + 数据库 CAS 并发一致性、事务边界精心设计。
- **AI Provider 抽象**：业务代码不绑定具体模型，DeepSeek / Ollama / Mock 三实现通过配置切换；结构化输出约束 + 多重校验 + 失败零写入可安全重试；后端权威裁决，不信任模型输出。
- **用户数据隔离**：注册 / 登录 / JWT 认证，业务数据归属由认证上下文决定，越权访问零副作用。
- **文档解析**：Apache Tika 解析 PDF / Word 简历，文件上传 → 文本提取 → AI 分析职责分离。
- **AI 调用记录**：场景 / 模型 / Token / 错误分类全量落库，JD / 简历 / 报告任务状态可观测。
- **工程化部署**：前后端多阶段镜像构建 + Docker Compose 三服务编排 + 健康检查 + 数据持久化，默认 Mock 模式零 API Key 一键启动。

## 核心能力

- **JD 分析**：AI 结构化解析岗位要求（技能、要求、考察方向）
- **简历解析**：支持粘贴文本或上传 PDF / Word 文件，AI 结构化解析（技能、项目、证据）
- **AI 模拟面试**：自适应出题，能力等级 L1（概念）→ L5（深度/高阶）
- **动态追问**：根据每轮回答的结构化证据决定追问（FOLLOW_UP）/ 切换技能（SWITCH）/ 结束（END）
- **能力评估**：逐题评分 + 五维度评分 + 技能表现 + JD 匹配
- **薄弱点分析**：按用户 × 技能的历史评分聚合判断，并生成针对性练习

## 核心业务流程

```text
简历 + 目标岗位 JD
        ↓
JD / 简历 AI 解析（结构化技能、要求、项目与证据）
        ↓
自适应模拟面试（AI 出题 → 回答 → AI 结构化分析 → 追问 / 切换技能 / 结束）
        ↓
能力评估（逐题评分 + 五维度评分 + 技能表现 + JD 匹配）
        ↓
薄弱点提取（按用户 × 技能的历史评分聚合，逐步判断）
        ↓
针对性练习（概念 / 原理 / 场景三类题目）
```

## 技术栈

**后端**

- Java 21、Spring Boot 4.1.1（Web MVC + Validation + Security）
- MyBatis-Plus 3.5.17、MySQL 8.0
- Spring AI 2.0.1（DeepSeek 原生模块 + Ollama 模块）+ 自定义 AiProvider 抽象
- Jackson 3（AI 结构化输出序列化）、Apache Tika 3.3.2（简历文件解析）
- JJWT 0.12.5（JWT 认证）、Lombok、Maven

**前端**

- Vue 3.5 + TypeScript、Vite 6、Element Plus 2.9、Axios + Vue Router 4

**部署**

- Docker 多阶段构建（Maven → JRE 21；Node → Nginx 1.28）
- Docker Compose 三服务编排（MySQL 8.0 + 后端 + 前端）、健康检查、命名卷持久化

## 系统架构

```mermaid
graph LR
    subgraph 浏览器
        B[浏览器<br/>127.0.0.1:8088]
    end
    subgraph Docker Compose
        F[frontend<br/>Nginx 静态服务 + /api 反向代理]
        BE[backend<br/>Spring Boot]
        DB[(mysql<br/>MySQL 8.0)]
    end
    subgraph 外部 AI（按配置启用）
        DS[DeepSeek API]
        OL[本地 Ollama]
    end
    B -->|静态资源 + 同源 /api| F
    F -->|/api 剥离前缀后转发| BE
    BE -->|JDBC| DB
    BE -.->|AiProvider| DS
    BE -.->|AiProvider| OL
```

职责划分：

- **前端**：页面交互与路由，统一通过同源 `/api` 请求后端，自动携带 JWT；生产环境由 Nginx 托管静态资源并反代 `/api`。
- **后端**：参数校验、业务编排、状态机、权限、数据、AI 调用记录与流程控制；AI 只提供分析与生成结果，后端权威裁决。
- **MySQL**：全部业务数据持久化，仅后端访问。
- **AI Provider**：`DeepSeekAiProvider` / `OllamaAiProvider` / `MockAiProvider` 三选一，业务代码不直接绑定具体模型。

完整说明见 [docs/architecture.md](docs/architecture.md)。

## 快速开始（Docker Compose，默认 Mock 模式）

前置条件：Docker Desktop（Windows / macOS）或 Docker Engine + Compose 插件；无需任何 AI API Key。

```bash
# 1. 准备环境变量（.env 已被 .gitignore 忽略，占位值即可启动 Mock 模式）
cp .env.example .env

# 2. 构建并启动三个服务（首次构建较慢）
docker compose up -d --build

# 3. 等待全部 healthy
docker compose ps
```

然后访问：**<http://127.0.0.1:8088>**（MySQL 调试口为 `127.0.0.1:13306`，后端不映射宿主机端口）。

完整部署说明（端口、环境变量、持久化、数据重置风险、端口冲突处理）见 [docs/deployment.md](docs/deployment.md)。

## 运行模式（AI）

| 模式 | 用途 | 需要 | 配置 |
|---|---|---|---|
| **Mock**（默认） | 开源体验 / 测试 / 演示，零成本全流程跑通 | 无 | 默认配置，无需任何操作 |
| **Ollama** | 本地模型开发 | 本地 Ollama 服务 + 已拉取的模型 | `AI_PROVIDER=ollama` + `SPRING_AI_MODEL_CHAT=ollama` |
| **DeepSeek** | 正式展示，真实模型质量 | DeepSeek API Key | `AI_PROVIDER=deepseek` + `SPRING_AI_MODEL_CHAT=deepseek` + `DEEPSEEK_API_KEY` |

Mock 输出用于验证系统流程，不代表真实模型评估质量。切换步骤、平台差异与实测情况见 [docs/ai-configuration.md](docs/ai-configuration.md)。

## 访问地址与基本使用流程

| 地址 | 说明 |
|---|---|
| http://127.0.0.1:8088 | 前端入口（仅回环地址） |
| http://127.0.0.1:13306 | MySQL 宿主机调试口（仅回环地址；后端走容器网络，不经此端口） |

使用流程：注册 / 登录 → 首页 → **岗位管理**（创建 JD → AI 解析）→ **简历管理**（粘贴或上传 PDF / Word → AI 解析）→ **模拟面试**（选择 JD 与简历 → 开始面试 → 逐轮回答与追问 → 结束）→ **面试报告**（生成五维度评估报告）→ **薄弱点管理** / **针对性练习**（概念 / 原理 / 场景三类题目）→ **历史面试**（回看历史会话）。

## 常用运维命令

```bash
docker compose ps                    # 容器与健康状态
docker compose logs -f [服务名]      # 跟踪日志（frontend / backend / mysql）
docker compose stop                  # 停止（数据保留）
docker compose start                 # 再次启动
docker compose restart backend       # 重启单个服务
docker compose down                  # 停止并删除容器（数据卷保留）
docker compose up -d --build         # 代码/配置变更后重建
```

## 数据持久化与数据重置（注意）

- MySQL 数据存放在命名卷 `mysql-data`；`stop` / `restart` / `down`（不带 `-v`）均不会删除数据。
- 初始化 SQL（`docs/v1-database-init.sql`、`docs/v2-phase4-ddl.sql`、`docs/v2-first-group-ddl.sql`、`docs/v2-fourth-group-ddl.sql`）**仅在数据目录为空的首次初始化时按文件名顺序执行**；修改脚本不会让已有数据卷自动重跑。
- **不要**执行 `docker compose down -v` 或删除数据卷，这会永久删除全部业务数据。需要全新数据库时的安全做法见 [docs/deployment.md](docs/deployment.md) 第 8 节。

## 本地开发方式（不使用 Docker）

### 后端

前置条件：JDK 21、Maven 3.9+、本地 MySQL 8.0 已启动。

1. 初始化数据库（四个脚本均需按顺序执行，均为幂等脚本，可重复执行）：

   ```bash
   mysql -u root -p < docs/v1-database-init.sql
   mysql -u root -p < docs/v2-phase4-ddl.sql
   mysql -u root -p < docs/v2-first-group-ddl.sql
   mysql -u root -p < docs/v2-fourth-group-ddl.sql
   ```

2. 准备本地敏感配置（**禁止提交 Git**）：创建 `src/main/resources/application-local.yaml`（该文件已被 `.gitignore` 忽略），内容示例（按需替换）：

   ```yaml
   spring:
     datasource:
       password: "本地数据库密码"
     ai:
       model:
         chat: none      # 或 deepseek / ollama
   ai:
     provider: mock      # 与 chat 成对：mock / deepseek / ollama
   jwt:
     secret: 本地开发用任意 32 字节以上字符串
   ```

   数据库密码也可通过环境变量 `MYSQL_PASSWORD` 提供，JWT 密钥可通过 `JWT_SECRET` 提供；AI 切换方式见 [docs/ai-configuration.md](docs/ai-configuration.md)。

3. 启动（默认端口 `8080`）：

   ```bash
   mvn spring-boot:run -Dspring-boot.run.profiles=local
   ```

### 前端

```bash
cd frontend
npm install
npm run dev
```

开发期由 Vite 代理将 `/api` 转发到 `http://localhost:8080` 并去掉前缀，与生产环境 Nginx 行为一致。生产构建：`npm run build`。

### 测试

测试为 MySQL 集成测试（`@SpringBootTest` + 真实 Mapper + Mock AI Provider，不依赖外部 API、零 Token 消耗）。Maven 已在 `pom.xml` 中为测试统一声明 `local,test` profile，因此直接运行：

```bash
mvn test
```

前置条件与本地启动一致（本地 MySQL 已运行、`application-local.yaml` 存在或设置了 `MYSQL_PASSWORD`）。测试事务全部回滚，不会污染业务数据。测试使用独立库 `ai_interview_test`（`DatabaseIsolationGuard` 启动期校验，连错库直接中止），详见 [docs/test-database-setup.md](docs/test-database-setup.md)。当前基线为 **754 个测试（0 失败 / 0 错误 / 3 跳过）**，跳过项为依赖独立验收库（3307）的 `AcceptanceDatabaseIsolationTest`。

## 数据库说明

- 数据库：`ai_interview`（MySQL 8.0，utf8mb4），共 **14 张表**。
- 初始化脚本（按此顺序执行，均为幂等脚本）：
  - `docs/v1-database-init.sql`：建库 + 13 张表（与实际库结构逐项核对一致）。
  - `docs/v2-phase4-ddl.sql`：Phase 4 DDL——`ai_call_log` 表 + `job_description_version.error_message`、`resume.status/error_message`、`interview_session.report_status/report_error_message` 状态列。
  - `docs/v2-first-group-ddl.sql`：第一组 DDL——`session_summary.coverage_summary`、`ai_call_log.scene` 注释。
  - `docs/v2-fourth-group-ddl.sql`：第四组 DDL——`session_summary.weakness_sources`、`answer_score`/`weak_point` 技能身份与聚合字段、索引/外键/CHECK（并删除旧唯一索引）。
  - Docker Compose 会在 MySQL 数据目录首次初始化时按上述顺序自动执行（`compose.yaml` 中 01→02→03→04）。
- 核心表：`users`、`job_description` / `job_description_version` / `job_description_analysis`、`resume` / `resume_analysis`、`interview_session` / `interview_message`、`answer_score`、`session_summary`、`weak_point`、`practice_question`、`ai_call_log`。
- 表间主要采用业务逻辑关联；唯一物理外键为 `answer_score.weak_point_id → weak_point.id`（`ON DELETE RESTRICT`，第四组新增）。关键唯一约束：`session_summary` 每会话一份报告、`answer_score` 每 ANALYSIS 消息一条、`weak_point` 同用户同技能身份一条活跃记录（生成列 `active_identity` + `uk_user_active_identity` 实现）、`practice_question` 每薄弱点每题型一题。

## 核心设计说明

### JD 与简历关系

> JD 决定主要考察范围，简历用于切入和验证。JD 与简历冲突时，JD 优先。

### 自适应面试

- 面试不是固定题目列表：系统根据每轮回答的结构化证据决定追问（FOLLOW_UP）、切换技能（SWITCH）或结束（END）；
- 能力等级 L1 概念 → L5 深度/高阶，允许根据回答证据跨层追问；
- 后端状态机（INIT → WAIT_ANSWER → FOLLOW_UP/SWITCH → END）+ 决策器负责状态迁移与技能范围约束，AI 只提供结构化建议；
- 并发一致性：数据库 CAS（状态抢占更新 + END 吸收态）先于消息写入，失败方零写入。

### 能力评估

- 五维度：技术深度（30%）、问题解决（25%）、项目真实性（20%）、沟通表达（10%）、JD 匹配（15%），后端按权重公式计算总分；
- 一次 AI 综合评分调用产出逐题评分 + 五维度 + 技能表现 + 总体评价，报告可追溯到消息证据。

### 薄弱点与练习

- 薄弱点不凭单次回答确定：按用户 × 技能的历史评分聚合（<6 两次形成、>7 两次改善、连续 3 次 ≥7 关闭），CLOSED 后再次低分开新周期；
- 每个活跃薄弱点生成概念 / 原理 / 场景三类针对性练习，幂等防重复。

### 上下文与 Token 控制

- 面试上下文不携带完整历史消息，只传结构化摘要（上一轮摘要 + 已考技能列表），避免 Token 膨胀；
- 历史信息压缩与只发送当前问题相关信息为可替换组件（`InterviewContextAssembler`）。

### AI 工程化（调用记录与任务状态）

- 每次 AI 调用落库 `ai_call_log`（场景 / Provider / 模型 / Token / 错误分类），独立事务保证业务回滚不影响日志；
- JD 解析 / 简历解析 / 报告生成采用 `0 未处理 → 1 处理中 → 2 完成 / 3 失败` 状态机 + 数据库 CAS，并发抢占失败方零写入，失败摘要安全脱敏。

## 简历项目描述

可参考以下要点将本项目写入简历：

> **AI 模拟面试与动态评估平台**（个人项目）
>
> - 基于 Spring Boot 4 + MyBatis-Plus + MySQL 的后端系统，集成 Spring AI，通过自定义 AiProvider 抽象支持 DeepSeek / Ollama / Mock 三模型切换；
> - 设计并实现「JD/简历结构化解析 → 自适应模拟面试 → 动态追问 → 五维度能力评估 → 薄弱点提取 → 针对性练习」完整业务闭环；
> - 用户体系：Spring Security + JWT 认证，业务数据按认证上下文隔离，越权访问零副作用；
> - 面试引擎采用状态机 + 后端权威裁决，AI 只提供结构化建议，保证技能范围、轮数上限与状态迁移不被模型输出破坏；
> - AI 工程实践：结构化输出约束与多重校验、失败零写入可安全重试、数据库 CAS 实现并发一致性、AI 调用日志与 Token 统计、任务状态机（0/1/2/3）；
> - 工程化部署：前后端多阶段 Docker 镜像 + Compose 三服务编排（健康检查、初始化脚本、命名卷持久化），默认 Mock 模式零 API Key 一键启动；
> - 编写 754 个集成与单元测试（Mock AI 全覆盖：正常流程 / 参数校验 / AI 失败 / 异常结构 / 并发竞争，零 API 消耗）；
> - Vue 3 + TypeScript + Element Plus 前端 9 个页面（登录 + 8 个业务页），前后端完整联调。

## 项目结构

```text
src/main/java/com/aiinterview/aiinterviewsystem/
├── controller/   HTTP 接口层（参数接收与校验）
├── service/      业务逻辑与流程编排（含 interview/ 状态机与 evaluate/ 评分规则）
├── mapper/       数据库访问（MyBatis-Plus）
├── entity/ dto/ vo/   数据模型三层边界
├── ai/           AI 调用层（jd / resume / interview / evaluate / practice 场景服务
│                 + provider/ 三实现 + AiCallRecorder 调用记录）
├── security/     JWT 认证（Token 生成 / 过滤器 / 当前用户解析）
├── common/       统一返回与全局异常处理
└── config/       配置类（AiProvider 装配 / CORS 等）
frontend/         Vue 3 前端工程（Dockerfile / nginx.conf 在内）
docs/             架构 / 部署 / AI 配置说明、测试数据库说明与数据库脚本
Dockerfile .dockerignore compose.yaml .env.example   容器化与编排（仓库根目录）
```

## V2 阶段进度

| 阶段 | 目标 | 状态 |
|---|---|---|
| Phase 1 | 用户体系与应用基础能力升级（注册 / 登录 / JWT / 数据隔离） | 已完成 |
| Phase 2 | AI Provider 与模型工程化升级（DeepSeek / Ollama / Mock） | 已完成 |
| Phase 3 | AI 输入与交互能力增强（Tika 简历文件解析） | 已完成 |
| Phase 4 | AI 应用工程化能力增强（调用记录 / Token 统计 / 任务状态） | 已完成 |
| Phase 5 | 工程交付与开源体验完善 | 已完成 |
| 第一～第四组 | 审计问题修复（技能覆盖 / 追问治理 / 技能身份与聚合 / 报告弱项来源） | 已完成 |
| 阶段 B | 工程治理（下线遗留接口、输入长度限制、重试治理） | 已完成 |
| 阶段 D | 部署完整性修复与封版验收（补齐 Compose 初始化 DDL、独立环境 Mock 闭环） | 已完成 |

## 常见问题

| 问题 | 说明 |
|---|---|
| 默认启动的 AI 是真实的吗？ | 不是。默认 Mock 模式用于验证流程，零成本零依赖；真实评估请按 [AI 配置说明](docs/ai-configuration.md) 切换 DeepSeek / Ollama |
| 修改了 `docs/*.sql` 为什么不生效？ | 初始化脚本仅在数据目录为空的首次初始化执行，见 [部署说明](docs/deployment.md) 第 7、8 节 |
| 端口被占用？ | 前端 8088 / MySQL 13306 均可改 `compose.yaml` 中 `ports` 左侧的宿主机端口 |
| Compose 环境与本地开发环境数据互通吗？ | 不互通：Compose 使用命名卷内独立的 MySQL 实例（13306），与宿主机本地 MySQL（3306）是两个数据库 |
| 忘记 JWT 密钥 / 数据库密码怎么办？ | `.env` 中均为占位值即可运行；生产环境务必更换 `JWT_SECRET`（≥32 字节）与数据库密码 |

## 文档索引

- [docs/architecture.md](docs/architecture.md)：系统架构说明（分层、AI 抽象、状态机、部署拓扑）
- [docs/deployment.md](docs/deployment.md)：Docker 部署说明（环境变量、持久化、初始化机制、常见问题）
- [docs/ai-configuration.md](docs/ai-configuration.md)：AI 配置说明（Mock / Ollama / DeepSeek 切换步骤与实测情况）
- [docs/test-database-setup.md](docs/test-database-setup.md)：测试数据库隔离与执行说明
- `docs/*.sql`：数据库初始化与迁移脚本（Compose 自动执行）

## 许可证

本项目基于 [MIT License](LICENSE) 开源。
