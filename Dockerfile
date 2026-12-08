# ============================================================
# 后端镜像：两阶段构建（Maven 构建 → JRE 21 运行）
#
# 本 Dockerfile 不包含任何密钥：数据库密码、JWT 密钥、模型 API Key
# 一律在运行时通过环境变量注入（见下方清单），禁止写入镜像层。
#
# 运行时环境变量（由 docker compose / docker run -e 提供）：
#   SPRING_DATASOURCE_URL      数据库地址（Compose 中以服务名 mysql 访问，非 localhost）
#   SPRING_DATASOURCE_USERNAME 数据库用户（应用专用账号，非 root）
#   MYSQL_PASSWORD             数据库密码（application.yaml 的 ${MYSQL_PASSWORD:} 占位符）
#   JWT_SECRET                 JWT 签名密钥（HS256，≥32 字节；缺失时启动失败）
#   AI_PROVIDER                mock | deepseek | ollama（与 SPRING_AI_MODEL_CHAT 成对）
#   SPRING_AI_MODEL_CHAT       none | deepseek | ollama
#   DEEPSEEK_API_KEY           仅 AI_PROVIDER=deepseek 时必填（Mock 模式留空即可启动）
# ============================================================

# ---- 阶段 1：构建 ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# 先复制 pom 预热依赖：源码变更时可复用本层缓存，避免重复下载
COPY pom.xml .
RUN mvn -B dependency:go-offline

COPY src ./src

# 测试边界说明（不得把"跳过测试"理解为"测试通过"）：
#   项目测试为 MySQL 集成测试（pom 中 surefire 强制 local,test profile，
#   需要真实数据库），镜像构建阶段没有也不应启动数据库服务，
#   因此构建期仅做编译 + 打包（-DskipTests）。
#   测试通道保持宿主机执行：mvn test（需本地 MySQL 与 MYSQL_PASSWORD/application-local.yaml）。
RUN mvn -B -DskipTests package

# ---- 阶段 2：运行 ----
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app

# 仅复制可执行 JAR：固定 artifact 名，避免 target/*.jar 通配符
# 误匹配 .jar.original / -sources.jar 等文件造成复制歧义。
COPY --from=build /build/target/ai-interview-system-0.0.1-SNAPSHOT.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
