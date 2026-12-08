# ============================================================
# 前端镜像：两阶段构建（Node 构建 → Nginx 静态服务）
#
# 构建上下文为 frontend/ 目录（见 compose.yaml 的 build.context）。
# 产物为纯静态资源，不含任何后端地址、密钥等敏感信息；
# 浏览器统一通过同源 /api 访问后端（由 Nginx 反向代理，见 nginx.conf）。
# ============================================================

# ---- 阶段 1：构建 ----
FROM node:20-alpine AS build
WORKDIR /app

# 先复制依赖清单预热缓存：源码变更时可复用本层，避免重复安装
COPY package.json package-lock.json ./
RUN npm ci

COPY . .
# vue-tsc 类型检查 + vite 生产构建（与本地 npm run build 一致）
RUN npm run build

# ---- 阶段 2：运行 ----
FROM nginx:1.28-alpine

COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf

EXPOSE 80
