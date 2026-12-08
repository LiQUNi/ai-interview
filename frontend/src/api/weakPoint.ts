import { http } from './request'

/**
 * 薄弱点相关接口与类型定义（与后端 VO 对齐）。
 * 后端路径：/weak-points、/weak-points/{id}（返回当前登录用户的数据）。
 */

/** 后端 WeakPointVO */
export interface WeakPoint {
  id: number
  userId: number
  skill: string
  /** CONCEPT / DEPTH / PROJECT_PRACTICE / COMMUNICATION */
  weaknessType: string
  description: string
  evidenceSummary?: string | null
  /** ACTIVE / IMPROVING / CLOSED */
  status: string
  lowScoreCount: number
  highScoreCount: number
  consecutivePassCount: number
  lastScoreId?: number | null
  lastScoreValue?: number | null
  createTime: string
  updateTime: string
  closeTime?: string | null
}

/** 当前用户薄弱点列表（后端：GET /weak-points，可选 status 过滤） */
export function listWeakPoints(status?: string): Promise<WeakPoint[]> {
  return http.get<WeakPoint[]>('/weak-points', { params: { status } })
}

/** 薄弱点详情（后端：GET /weak-points/{id}） */
export function getWeakPoint(id: number): Promise<WeakPoint> {
  return http.get<WeakPoint>(`/weak-points/${id}`)
}
