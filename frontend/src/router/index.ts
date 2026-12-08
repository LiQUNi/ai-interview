import { createRouter, createWebHistory } from 'vue-router'
import MainLayout from '../layout/MainLayout.vue'
import LoginView from '../views/LoginView.vue'
import { navItems } from '../layout/menu'
import { isLoggedIn } from '../auth'

const APP_TITLE = 'AI 模拟面试与动态评估平台'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    // 登录页独立于 MainLayout，未登录用户访问登录页时不会被守卫再次重定向
    {
      path: '/login',
      name: 'login',
      component: LoginView,
      meta: { title: '登录' },
    },
    {
      path: '/',
      component: MainLayout,
      children: navItems.map((item) => ({
        path: item.path,
        name: item.name,
        component: item.component,
        meta: { title: item.title },
      })),
    },
  ],
})

// 全局登录守卫：
// - 未登录访问业务页面：跳转登录页并携带原目标路径，登录成功后返回；
// - 已登录访问登录页：跳转默认业务首页；
// - 登录态仅由本地 Token 是否存在判断，Token 有效性由后端每次请求校验（401 时清态重登）。
router.beforeEach((to) => {
  const loggedIn = isLoggedIn()
  if (to.path !== '/login' && !loggedIn) {
    return { path: '/login', query: to.fullPath === '/' ? undefined : { redirect: to.fullPath } }
  }
  if (to.path === '/login' && loggedIn) {
    return { path: '/' }
  }
  return true
})

// 路由切换后同步浏览器页面标题
router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} - ${APP_TITLE}` : APP_TITLE
})

export default router
