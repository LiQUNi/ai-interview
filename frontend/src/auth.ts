/**
 * 前端登录态管理：
 * 保存登录接口返回的 JWT 与用户名，提供读取、写入与清除能力。
 * 采用 localStorage 的简单实现，与当前项目规模匹配，不引入状态管理库。
 */

const TOKEN_KEY = 'ai_interview_token'

const USERNAME_KEY = 'ai_interview_username'

/** 读取当前 JWT；未登录返回 null */
export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY)
}

/** 读取当前登录用户名；未登录返回 null（仅用于展示，业务身份一律以后端 JWT 为准） */
export function getUsername(): string | null {
  return localStorage.getItem(USERNAME_KEY)
}

/** 是否已登录（仅表示本地存在 Token，有效性由后端每次请求校验） */
export function isLoggedIn(): boolean {
  return !!getToken()
}

/** 登录成功后写入登录态 */
export function setAuth(token: string, username: string): void {
  localStorage.setItem(TOKEN_KEY, token)
  localStorage.setItem(USERNAME_KEY, username)
}

/** 登出 / Token 失效时清除登录态 */
export function clearAuth(): void {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(USERNAME_KEY)
}
