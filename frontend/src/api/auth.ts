import { http } from './request'

/**
 * 认证相关接口与类型定义（与后端 DTO / VO 对齐）。
 * 后端路径：/auth/register、/auth/login。
 */

/** 后端 UserVO（注册返回；email 当前未录入，可能为 null） */
export interface AuthUser {
  id: number
  username: string
  email?: string | null
}

/** 后端 LoginVO：登录成功返回 JWT 与用户基础信息 */
export interface LoginResult {
  token: string
  userId: number
  username: string
}

/** 注册（后端：POST /auth/register；成功后需重新登录，不直接进入业务页面） */
export function register(params: { username: string; password: string }): Promise<AuthUser> {
  return http.post<AuthUser>('/auth/register', params)
}

/** 登录（后端：POST /auth/login；成功后保存返回的 token 与 username） */
export function login(params: { username: string; password: string }): Promise<LoginResult> {
  return http.post<LoginResult>('/auth/login', params)
}
