# AI 配置说明（Mock / Ollama / DeepSeek）

> 本文档基于 2026-10-16 仓库实际配置编写：`config/AiProviderConfig.java`、`src/main/resources/application.yaml`、`compose.yaml`、`.env.example`。
> 三种模式对应三种使用场景：**默认开源体验 / 测试 = Mock，本地开发 = Ollama，正式展示 = DeepSeek**。

## 1. 配置机制（两个属性必须成对）

AI 由两个配置共同决定，**缺一或错配都会导致 AI 不可用**：

| 属性 | 环境变量（Compose） | 作用 |
|---|---|---|
| `ai.provider` | `AI_PROVIDER` | 选择唯一生效的 `AiProvider` Bean：`mock` / `deepseek` / `ollama`（`AiProviderConfig` 按条件装配） |
| `spring.ai.model.chat` | `SPRING_AI_MODEL_CHAT` | 控制 Spring AI 是否装配模型客户端 `ChatModel`：`none` / `deepseek` / `ollama` |

正确的成对组合（三选一）：

| `ai.provider` | `spring.ai.model.chat` | 附加要求 |
|---|---|---|
| `mock` | `none` | 无（默认组合，无需任何外部服务） |
| `deepseek` | `deepseek` | `DEEPSEEK_API_KEY`（环境变量） |
| `ollama` | `ollama` | 本地 Ollama 服务已启动且模型已拉取 |

错误情况的行为（均为设计内行为）：

- 未声明 `ai.provider` 时回退 `deepseek`；若此时 `chat=none`，应用**正常启动**，调用 AI 时报明确配置错误——不会随机选择 Provider。
- `ai.provider` 取值不在三者内：容器中无任何 Provider Bean，应用**启动失败**（配置错误在启动期暴露）。
- 两个属性不成对（如 `provider=deepseek` + `chat=none`）：DeepSeek Provider 存在但无 ChatModel，调用时返回"AI服务未配置"类明确错误。

## 2. Mock（默认，推荐首次体验 / 测试）

- **定位**：默认开源体验模式。不依赖网络、不依赖 API Key、不依赖本地模型服务。
- **适用**：自动化测试、首次体验、演示环境、无网络环境。
- **配置**：Docker Compose 下无需任何操作（`compose.yaml` 默认 `AI_PROVIDER=mock` + `SPRING_AI_MODEL_CHAT=none`，`DEEPSEEK_API_KEY` 留空）。
- **注意**：Mock 输出用于**验证系统流程**（解析 → 面试 → 评估 → 报告全链路可跑通），不代表真实模型评估质量。

## 3. Ollama（本地开发）

### 3.1 前置条件

1. 安装并启动 Ollama（<https://ollama.com>），默认监听 `http://localhost:11434`。
2. 拉取所需模型（以下为示例，可换成其他已支持的模型）：

   ```bash
   ollama pull qwen2.5
   ```

### 3.2 宿主机本地开发（不使用 Docker）

在 `src/main/resources/application-local.yaml`（已被 `.gitignore` 忽略的本地文件）中配置：

```yaml
spring:
  ai:
    model:
      chat: ollama        # 装配 OllamaChatModel
    ollama:
      base-url: http://localhost:11434   # 默认值，可省略
      chat:
        model: qwen2.5    # 必须是已在 Ollama 中拉取的模型
        temperature: 0.2  # 低温度保证结构化输出稳定

ai:
  provider: ollama        # 与 chat: ollama 成对
```

（`application.yaml` 中已有对应的注释示例，取消注释并修改即可。）

### 3.3 Docker Compose 模式（容器内后端连宿主机 Ollama）

Ollama 服务**不在 Compose 内**（保持 Compose 三服务结构），容器内的后端通过宿主机地址访问。修改 `.env`：

```bash
AI_PROVIDER=ollama
SPRING_AI_MODEL_CHAT=ollama
# 后端容器访问宿主机 Ollama（详见下方平台说明）
SPRING_AI_OLLAMA_BASE_URL=http://host.docker.internal:11434
SPRING_AI_OLLAMA_CHAT_MODEL=qwen2.5
```

然后重建后端（环境变量变化会触发重建，MySQL / 前端不受影响）：

```bash
docker compose up -d
docker compose logs -f backend
```

平台差异（**必须依据当前环境选择**）：

- **Docker Desktop（Windows / macOS）**：`http://host.docker.internal:11434` 开箱可用（当前 `compose.yaml` 注释即按此方式说明）。
- **Linux Docker Engine**：`host.docker.internal` 默认不可用。需在 `compose.yaml` 的 `backend` 服务下追加 `extra_hosts: ["host.docker.internal:host-gateway"]`，或改用宿主机局域网 IP（如 `http://192.168.x.x:11434`）。
- 注意 Ollama 监听范围：部分安装默认只监听回环地址，容器无法访问时需配置 `OLLAMA_HOST=0.0.0.0`（请查阅 Ollama 官方文档并自行评估暴露风险）。

### 3.4 实测情况（如实记录）

- **宿主机直连模式**：Phase 2 Task 4-B 曾以真实 Ollama 运行验证（`provider=ollama` + `chat=ollama` 全流程调用通过）。
- **容器化路径**（容器内后端经 `host.docker.internal` 访问宿主机 Ollama）：**截至本任务（Phase 5 Task 4）未实际验证**。上述配置方式依据 Spring AI 官方属性与 `compose.yaml` 注释整理，使用前请自行验证。

## 4. DeepSeek（正式展示）

### 4.1 安全获取与设置 API Key

1. 在 DeepSeek 开放平台创建 API Key。
2. Key 只允许出现在**本地 `.env`（已 gitignore）或运行时环境变量**，**禁止**写入仓库任何文件、镜像层或提交记录。

### 4.2 Docker Compose 模式

修改 `.env`：

```bash
AI_PROVIDER=deepseek
SPRING_AI_MODEL_CHAT=deepseek
DEEPSEEK_API_KEY=sk-你的真实Key（仅存在于本地 .env）
```

重建后端：

```bash
docker compose up -d
docker compose logs -f backend
```

模型与参数使用后端默认配置：`deepseek-chat`，temperature 0.2（`application.yaml` 的 `spring.ai.deepseek.chat.*`），连接超时 10s / 读取超时 120s（同步阻塞调用，与前端 120s 超时对齐）。

### 4.3 宿主机本地开发（不使用 Docker）

在 `application-local.yaml` 中配置 `chat: deepseek` + `ai.provider: deepseek`，API Key 通过环境变量 `DEEPSEEK_API_KEY` 提供（也可写入该本地文件，但更推荐环境变量）。

### 4.4 实测情况（如实记录）

- **宿主机本地开发模式**：DeepSeek 真实调用经 Phase 2 / 3 / 4 多个阶段实际验证（JD 解析、简历解析、面试、评估等场景）。
- **Compose 容器内 DeepSeek 模式**：截至本任务（Phase 5 Task 4）未实际调用验证（Task 3 容器联调使用 Mock 模式，零 API 消耗）。配置路径与宿主机模式完全一致（同一镜像、同一环境变量绑定），但容器内真实调用未重新实测。

## 5. 模式切换对照速查

| 场景 | `AI_PROVIDER` | `SPRING_AI_MODEL_CHAT` | 额外配置 |
|---|---|---|---|
| 首次体验 / 测试 / 演示（默认） | `mock` | `none` | 无 |
| 本地模型开发 | `ollama` | `ollama` | 本地 Ollama 服务 + 模型已拉取；容器模式另配 `SPRING_AI_OLLAMA_BASE_URL` / `SPRING_AI_OLLAMA_CHAT_MODEL` |
| 正式展示 | `deepseek` | `deepseek` | `DEEPSEEK_API_KEY` |

## 6. 常见问题

| 现象 | 原因与处理 |
|---|---|
| 调用 AI 报"AI服务未配置" | `ai.provider` 与 `spring.ai.model.chat` 不成对，或 Provider 所需的 ChatModel 未装配（见第 1 节） |
| 应用启动失败（无法装配 AiProvider） | `AI_PROVIDER` 取值不在 mock/deepseek/ollama 内 |
| DeepSeek 返回超时 | 读取超时上限 120s（同步调用）；确认网络可达与 Key 有效；业务侧可重试（失败零写入，可安全重试） |
| Ollama 容器模式连接失败 | 检查平台差异（第 3.3 节）：Linux 下 `host.docker.internal` 不可用；确认 Ollama 已启动、模型已 `ollama pull`、监听地址对容器可达 |
| Mock 输出质量差 / 评估不合理 | 属预期：Mock 用于验证流程，不代表真实模型能力，请切换 DeepSeek / Ollama |
