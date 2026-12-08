import axios, { type AxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'
import { clearAuth, getToken } from '../auth'

/**
 * 全局 Axios 实例与统一响应处理。
 *
 * 后端约定：所有响应 HTTP 200，业务结果在 body 中：
 * { code: 200 | 400, message: string, data: T | null }
 * 因此必须检查响应体中的 code，而不能依赖 HTTP 状态码。
 *
 * 统一处理规则（页面无需重复实现）：
 * - code === 200：解包返回 data（data 可能为 null，表示"无数据/未生成"，不是失败）；
 * - 其他业务 code：弹出后端 message，Promise 拒绝；
 * - 网络错误 / 超时 / 服务不可达：弹出中文提示，Promise 拒绝；
 * - HTTP 401（未认证）：清除本地登录态并跳转登录页，避免循环跳转与重复弹窗；
 * - HTTP 403（无权限）：保留登录态，仅提示无权限。
 */
export interface ApiResult<T> {
  code: number
  message: string
  data: T
}

/** 请求级扩展配置：silent=true 时不弹出全局错误提示（如轮询查询），由调用方自行处理 */
export interface HttpRequestConfig extends AxiosRequestConfig {
  silent?: boolean
}

const request = axios.create({
  baseURL: '/api',
  // 后端 AI 接口为同步阻塞调用，读超时上限 120s，故此处 timeout 与其对齐
  timeout: 120_000,
})

request.interceptors.request.use((config) => {
  // 自动携带 JWT：本地存在 Token 时统一附 Authorization 头，由后端校验有效性。
  // 注册 / 登录为公开接口，未登录时没有 Token 自然不会附加，不受影响；
  // 已登录但 Token 过期时后端对该接口 permitAll，附加过期 Token 也不影响登录流程。
  const token = getToken()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

request.interceptors.response.use(
  (response) => {
    const body = response.data as ApiResult<unknown>
    if (body && typeof body === 'object' && typeof body.code === 'number') {
      if (body.code === 200) {
        return body.data as never
      }
      const message = body.message || '请求失败'
      if (!(response.config as HttpRequestConfig)?.silent) {
        ElMessage.error(message)
      }
      return Promise.reject(new Error(message))
    }
    if (!(response.config as HttpRequestConfig)?.silent) {
      ElMessage.error('服务响应格式不正确')
    }
    return Promise.reject(new Error('服务响应格式不正确'))
  },
  (error) => {
    const config = (error?.config ?? {}) as HttpRequestConfig
    const status: number | undefined = error?.response?.status
    const url: string = error?.config?.url ?? ''
    if (status === 401) {
      // 未认证：后端要求重新登录。清除本地登录态并跳转登录页（带原目标路径）。
      // 登录页自身的请求失败不在此处理，避免"清态 + 跳转"打断登录流程。
      const isAuthRequest = url.startsWith('/auth/')
      if (!isAuthRequest) {
        clearAuth()
        const redirect = encodeURIComponent(
          window.location.pathname + window.location.search,
        )
        if (!window.location.pathname.startsWith('/login')) {
          ElMessage.error('登录已过期，请重新登录')
          window.location.assign(`/login?redirect=${redirect}`)
        }
        return Promise.reject(error)
      }
    }
    let message = '网络异常，请稍后重试'
    if (status === 403) {
      // 无权限：Token 本身可能有效，只提示，不清理登录态
      message = '无权限访问'
    } else if (error?.code === 'ECONNABORTED' || String(error?.message ?? '').includes('timeout')) {
      message = '请求超时，请稍后重试'
    } else if (error?.response) {
      message = '服务异常，请稍后重试'
    }
    if (!config.silent) {
      ElMessage.error(message)
    }
    return Promise.reject(error)
  },
)

/**
 * 类型化请求封装：拦截器已解包 data，调用方直接获得业务数据类型。
 */
export const http = {
  get: <T>(url: string, config?: HttpRequestConfig) =>
    request.get(url, config) as unknown as Promise<T>,
  post: <T>(url: string, data?: unknown, config?: HttpRequestConfig) =>
    request.post(url, data, config) as unknown as Promise<T>,
}

export default request
