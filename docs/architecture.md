# 系统架构说明

> 本文档基于 2026-10-16 仓库实际代码、配置与部署结构编写。
> 实际代码与配置优先于本文档；若发现不一致，以代码为准并更新本文。

## 1. 总体架构

系统由三个服务构成：**前端（Vue 3 + Nginx）**、**后端（Spring Boot）**、**数据库（MySQL 8.0）**，通过 Docker Compose 一键部署。AI 能力由后端通过统一的 `AiProvider` 抽象接入外部模型（DeepSeek 云端 API / Ollama 本地模型）或内置 Mock 实现。

```mermaid
graph LR
    subgraph 浏览器
        B[浏览器<br/>127.0.0.1:8088]
    end
    subgraph Docker Compose
        F[frontend<br/>Nginx 静态服务 + /api 反向代理]
        BE[backend<br/>Spring Boot 4.1.1]
        DB[(mysql<br/>MySQL 8.0)]
    end
    subgraph 外部 AI（可选，按配置启用）
        DS[DeepSeek API]
        OL[本地 Ollama]
    end
    B -->|静态资源 + 同源 /api| F
    F -->|/api 剥离前缀后转发| BE
    BE -->|JDBC| DB
    BE -.->|AiProvider: deepseek| DS
    BE -.->|AiProvider: ollama| OL
```

- 浏览器只访问前端入口 `http://127.0.0.1:8088`，所有 API 请求走同源 `/api` 前缀，由 Nginx 转发给 Compose 网络内的 `backend` 服务（`http://backend:8080/`，并剥离 `/api` 前缀）。
- 浏览器侧不出现 `backend` / `mysql` 等容器内部服务名，也不直接暴露后端端口（后端服务不映射宿主机端口）。
- 数据库只被后端访问；宿主机 13306 端口仅供开发调试，仅绑定回环地址。

## 2. 前端（Vue 3 + TypeScript + Vite）

- **框架**：Vue 3.5 + TypeScript + Vite 6 + Element Plus 2.9 + Axios + Vue Router 4。
- **页面**：登录页 + 8 个业务页（首页、岗位管理、简历管理、模拟面试、面试报告、薄弱点管理、针对性练习、历史面试），统一挂在 `MainLayout` 布局下，菜单配置集中于 `src/layout/menu.ts`。
- **路由**：`createWebHistory`（history 模式），带全局登录守卫——未登录访问业务页跳转登录页并携带回跳地址；登录态由本地 Token 存在性判断，Token 有效性由后端每次请求校验（401 时清除登录态并重登）。
- **请求层**：Axios 实例 `baseURL: '/api'`（同源相对路径，不依赖后端地址配置），请求拦截器自动携带 `Authorization: Bearer <token>`；响应统一处理业务 `code`、401/403、超时（120s，与后端 AI 同步调用上限对齐）。
- **生产部署**：`vite build` 产物为纯静态资源，由 Nginx 1.28（`frontend/nginx.conf`）服务：
  - `location /` 使用 `try_files $uri $uri/ /index.html` 支持 history 路由刷新与直达；
  - `location /api/` 反向代理到 `http://backend:8080/`（前缀剥离，与 Vite dev 代理行为一致），读/写超时 150s（为后端 AI 120s 上限留余量）。

## 3. 后端分层（Spring Boot）

严格分层，业务逻辑必须位于 Service 层：

```mermaid
graph TD
    C[controller<br/>参数接收 / 校验 / 返回响应] --> S[service<br/>业务逻辑与流程编排]
    S --> M[mapper<br/>MyBatis-Plus 数据访问]
    S --> AI[ai 场景服务<br/>jd / resume / interview / evaluate / practice]
    AI --> P[AiProvider 抽象<br/>DeepSeek / Ollama / Mock]
    M --> DB[(MySQL)]
    P --> EXT[外部模型或内置 Mock]
```

- `controller/`：HTTP 接口层，只负责参数接收、校验与响应封装，不写业务逻辑。
- `service/`：业务逻辑与流程编排（含 `interview/` 面试状态机与 `evaluate/` 评分规则）。
- `mapper/`：MyBatis-Plus 数据访问。
- `ai/`：AI 调用层，按业务场景拆分（JD 分析、简历分析、面试出题/回答分析、综合评分、练习生成）+ `provider/` Provider 实现 + `AiCallRecorder` 调用记录。
- `security/`：JWT 认证（`JwtTokenProvider` / `JwtAuthenticationFilter` / `SecurityConfig` / `CurrentUserProvider`）。
- `common/`：统一返回结构与全局异常处理。
- 数据模型三层边界：`entity`（表实体）/ `dto`（请求参数）/ `vo`（响应视图）。

## 4. AI Provider 抽象

```mermaid
graph TD
    SCENE[业务场景 AI 服务<br/>JD 解析 / 简历解析 / 面试 / 评估 / 练习] --> IF[AiProvider 接口<br/>callForJson systemPrompt, userContent]
    IF --> DS[DeepSeekAiProvider<br/>Spring AI + DeepSeek API]
    IF --> OL[OllamaAiProvider<br/>Spring AI + 本地 Ollama]
    IF --> MK[MockAiProvider<br/>内置规则输出，无网络无 Key]
    CFG[AiProviderConfig<br/>按 ai.provider 条件装配，三选一] -.装配.-> IF
```

- **统一接口**：`AiProvider.callForJson(systemPrompt, userContent)` 返回统一结果 `AiCallResult`（解析后的 JSON 内容 + Provider 名 + 模型名 + Token 元数据）。
- **条件装配**：`AiProviderConfig` 按自定义属性 `ai.provider` 装配唯一生效的 Provider Bean（`deepseek` / `ollama` / `mock` 三条件互斥，容器中最多一个）。缺省回退 `deepseek`；取值非法时无任何 Provider Bean，应用启动失败（配置错误在启动期暴露）。
- **成对配置**：`ai.provider` 必须与 `spring.ai.model.chat` 成对（详见 [docs/ai-configuration.md](./ai-configuration.md)）。
- **实现差异**：DeepSeek 使用 JSON_OBJECT 输出约束；Ollama 不设 Prompt 级 JSON 参数（由提示词 + 容错解析保证）；Mock 不依赖 ChatModel，输出由规则生成。
- **结构化输出保障**：所有场景要求 JSON 输出，经 `AiResponseParser` 容错提取 + 字段/枚举校验，校验失败抛分类异常且**失败零写入**（可安全重试）。
- **后端权威裁决**：AI 只提供结构化建议（如追问/切换/结束、评分），状态迁移、技能范围、轮数上限等由后端状态机与决策器裁决，不信任模型输出。

## 5. 简历文件解析（Apache Tika）

- 上传 PDF / Word 简历 → Tika 3.3.2 提取纯文本 → 文本进入 AI 简历解析流程。
- 职责分离：Tika 只负责文件解析，AI 负责内容理解。
- 限制：文件不落盘、不持久化（提取文本复用 `resume.content`）；单文件上限 10MB、请求上限 12MB；扫描版 PDF 无 OCR，返回明确错误提示。

## 6. 认证、JWT 与数据隔离

- 注册 / 登录：`POST /auth/register`、`POST /auth/login` 为 Security 放行的公开端点，其余接口全部需要 JWT。
- JWT：HS256 签名，密钥来自环境变量 `JWT_SECRET`（至少 32 字节，缺失时后端启动失败——安全快速失败）；Token 默认有效期 24 小时（`jwt.expiration-seconds: 86400`）。
- 数据隔离：业务数据归属用户由认证上下文决定——`JwtAuthenticationFilter` 解析 Token → `CurrentUserProvider` 提供当前用户 → Service 层按当前用户读写数据。请求参数中不传递用户 ID，越权访问返回 403 且不触发 AI 调用与写库。

## 7. AI 调用记录与任务状态管理（Phase 4）

### 7.1 调用日志

- 表 `ai_call_log`：每次 AI 调用记录用户、场景（JD_ANALYSIS / RESUME_ANALYSIS / QUESTION_GENERATION / ANSWER_ANALYSIS / EVALUATION / PRACTICE_GENERATION）、Provider、模型名、成功/失败状态、错误分类与消息、Token 用量（未知存 NULL，不以 0 冒充）、业务对象关联（business_type / business_id）。
- 独立事务落库（`REQUIRES_NEW`）：业务事务回滚不影响日志保留；日志写入失败不反向破坏业务成功结果。
- 隐私边界：不保存 Prompt、模型输出、简历、JD、面试回答等业务原文。

### 7.2 任务状态机（JD 解析 / 简历解析 / 报告生成）

```mermaid
stateDiagram-v2
    [*] --> 0未处理
    0未处理 --> 1处理中 : claim CAS（0,2,3 → 1）
    2已完成 --> 1处理中 : claim（再次处理）
    3失败 --> 1处理中 : claim（重试）
    1处理中 --> 2已完成 : markSuccess CAS（清空错误摘要）
    1处理中 --> 3失败 : markFailed CAS（写入安全错误摘要）
```

- 状态：`0 未处理 → 1 处理中 → 2 已完成 / 3 失败`。
- 数据库 CAS（`UPDATE ... WHERE status IN (...)` 受影响行数判断）实现并发一致性：抢占失败方零写入。
- 载体：JD 解析 → `job_description_version`；简历解析 → `resume.status`；报告生成 → `interview_session.report_status`。
- 失败摘要为固定中文文案，不含异常原文（技术细节仅存 `ai_call_log` 与服务端日志）。

### 7.3 面试引擎状态机

- 面试会话状态：`INIT → WAIT_ANSWER → FOLLOW_UP / SWITCH → END`；AI 只给出结构化建议（追问 / 切换技能 / 结束），后端决策器负责状态迁移、技能范围与轮数上限。
- 能力等级 L1（概念）→ L5（深度/高阶），允许根据回答证据跨层追问。
- 并发一致性同样使用数据库 CAS（状态抢占 + END 吸收态），先于消息写入。

## 8. Docker Compose 部署拓扑

| 服务 | 镜像 | 宿主机访问 | 说明 |
|---|---|---|---|
| `frontend` | `ai-interview-frontend:latest`（node 构建 → nginx:1.28-alpine） | `127.0.0.1:8088`（仅回环） | 静态资源 + `/api` 反代 |
| `backend` | `ai-interview-v2:latest`（maven 构建 → temurin:21-jre-jammy） | 不映射（宿主 8080 保留给本地开发） | 仅 Compose 网络内 8080 |
| `mysql` | `mysql:8.0` | `127.0.0.1:13306`（仅回环） | 数据卷 `mysql-data` |

- **启动顺序**：`mysql` 健康（`mysqladmin ping`，初始化脚本执行完毕才算健康）→ `backend` 健康（curl 真实放行端点 `/auth/login`，任意 HTTP 响应即表示 Web 层就绪）→ `frontend` 启动。全部通过 `depends_on: condition: service_healthy` 表达，而非仅依赖启动顺序。
- **数据库初始化**：`docs/v1-database-init.sql`（01，建库 + 13 张表）与 `docs/v2-phase4-ddl.sql`（02，`ai_call_log` + 状态列，幂等预检）挂载到 `/docker-entrypoint-initdb.d/`，仅在数据目录为空的首次初始化时按文件名顺序执行。共 14 张表。
- 详见 [docs/deployment.md](./deployment.md)。

## 9. 明确不包含的组件

V2 刻意不引入与当前规模不匹配的组件：无微服务拆分、无 Redis / MQ / Kafka、无 RAG 与知识库、无 Agent 框架、无模型管理平台、无分布式任务系统。

## 10. 关键文档索引

- [docs/deployment.md](./deployment.md)：部署与运维说明。
- [docs/ai-configuration.md](./ai-configuration.md)：Mock / Ollama / DeepSeek 三种模式配置。
- [docs/test-database-setup.md](./test-database-setup.md)：测试数据库隔离与执行说明。
