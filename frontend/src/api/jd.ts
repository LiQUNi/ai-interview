import { http } from './request'

/**
 * JD 相关接口与类型定义（与后端 DTO / VO 对齐）。
 * 后端路径：/job-descriptions（经 Vite 代理转发，前端统一带 /api 前缀）。
 */

/** 后端 JobDescriptionVersionVO */
export interface JdVersion {
  id: number
  jobDescriptionId: number
  version: number
  title: string
  content: string
  /** 0待解析 1解析中 2解析完成 3解析失败 */
  status: number
  createTime: string
  updateTime: string
}

/** 后端 JobDescriptionVO（title/content 在 latestVersion 上，主记录无这两个字段） */
export interface JobDescription {
  id: number
  userId: number
  createTime: string
  updateTime: string
  latestVersion: JdVersion | null
}

/** 后端 JdAnalysisResult.JdSkillItem */
export interface JdSkill {
  name: string
  importance: string
}

/** 后端 JdAnalysisResult */
export interface JdAnalysisResult {
  position: string
  positionLevel?: string | null
  skills: JdSkill[]
  requirements: string[]
  testDirections: string[]
}

/** 后端 JobDescriptionAnalysisVO */
export interface JdAnalysis {
  id: number
  jobDescriptionVersionId: number
  /** 0分析中 1分析成功 2分析失败 */
  status: number
  analysisResult: JdAnalysisResult
  modelName: string
  createTime: string
}

export interface CreateJdParams {
  title: string
  content: string
}

/** 创建 JD（后端：POST /job-descriptions；归属用户由后端认证上下文决定，不由前端传入） */
export function createJd(params: CreateJdParams): Promise<JobDescription> {
  return http.post<JobDescription>('/job-descriptions', params)
}

/** 当前用户 JD 列表（后端：GET /job-descriptions，id 倒序，返回当前登录用户的数据） */
export function listJds(): Promise<JobDescription[]> {
  return http.get<JobDescription[]>('/job-descriptions')
}

/** JD 详情（后端：GET /job-descriptions/{id}） */
export function getJd(id: number): Promise<JobDescription> {
  return http.get<JobDescription>(`/job-descriptions/${id}`)
}

/** 触发 AI 分析（后端：POST /job-descriptions/{id}/analyze，同步阻塞，最长约 120s） */
export function analyzeJd(id: number): Promise<JdAnalysis> {
  return http.post<JdAnalysis>(`/job-descriptions/${id}/analyze`)
}

/** 查询最新分析结果（后端：GET /job-descriptions/{id}/analysis；从未分析时返回 null，不是失败） */
export function getJdAnalysis(id: number): Promise<JdAnalysis | null> {
  return http.get<JdAnalysis | null>(`/job-descriptions/${id}/analysis`)
}
