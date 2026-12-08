<template>
  <el-container class="layout">
    <el-aside :width="isCollapsed ? '64px' : '220px'" class="layout-aside">
      <div class="logo" @click="router.push('/')">
        <span class="logo-text">{{ isCollapsed ? 'AI' : 'AI 模拟面试' }}</span>
      </div>
      <el-menu
        class="layout-menu"
        :collapse="isCollapsed"
        :collapse-transition="false"
        :default-active="activePath"
        router
      >
        <el-menu-item v-for="item in navItems" :key="item.path" :index="item.path">
          <el-icon><component :is="item.icon" /></el-icon>
          <template #title>{{ item.title }}</template>
        </el-menu-item>
      </el-menu>
    </el-aside>
    <el-container class="layout-body">
      <el-header class="layout-header">
        <el-icon class="collapse-btn" @click="isCollapsed = !isCollapsed">
          <component :is="isCollapsed ? Expand : Fold" />
        </el-icon>
        <span class="page-title">{{ pageTitle }}</span>
        <div class="header-user">
          <span class="username">{{ displayName }}</span>
          <el-button link type="primary" @click="handleLogout">退出登录</el-button>
        </div>
      </el-header>
      <el-main class="layout-main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Expand, Fold } from '@element-plus/icons-vue'
import { navItems } from './menu'
import { clearAuth, getUsername } from '../auth'

const route = useRoute()
const router = useRouter()

/** 侧边栏折叠状态（窄屏时可手动收起） */
const isCollapsed = ref(false)

/** 当前菜单高亮：与路由路径保持一致 */
const activePath = computed(() => route.path)

/** 顶部页面标题：与路由 meta 同步 */
const pageTitle = computed(() => (route.meta.title as string) ?? '')

/** 当前登录用户展示名：后端登录响应携带 username；缺失时使用中性文案 */
const displayName = computed(() => getUsername() || '当前用户')

/** 登出：清除本地登录态并返回登录页 */
function handleLogout() {
  clearAuth()
  router.push('/login')
}
</script>

<style scoped>
.layout {
  height: 100%;
}

.layout-aside {
  display: flex;
  flex-direction: column;
  background: #ffffff;
  border-right: 1px solid #e4e7ed;
  transition: width 0.2s;
}

.logo {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 56px;
  flex-shrink: 0;
  border-bottom: 1px solid #e4e7ed;
  cursor: pointer;
  overflow: hidden;
}

.logo-text {
  font-size: 16px;
  font-weight: 600;
  color: #409eff;
  white-space: nowrap;
}

.layout-menu {
  flex: 1;
  border-right: none;
}

.layout-body {
  min-width: 0;
}

.layout-header {
  display: flex;
  align-items: center;
  gap: 12px;
  background: #ffffff;
  border-bottom: 1px solid #e4e7ed;
}

.collapse-btn {
  font-size: 18px;
  color: #606266;
  cursor: pointer;
}

.collapse-btn:hover {
  color: #409eff;
}

.page-title {
  font-size: 16px;
  font-weight: 600;
  color: #303133;
}

.header-user {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 4px;
}

.username {
  font-size: 14px;
  color: #606266;
}

.layout-main {
  background: #f5f7fa;
  padding: 24px;
  overflow: auto;
}
</style>
