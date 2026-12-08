import { http } from './request'

/**
 * 简历相关接口与类型定义（与后端 DTO / VO 对齐）。
 * 后端路径：/resumes（经 Vite 代理转发，前端统一带 /api 前缀）。
 * 支持纯文本创建与文件上传（PDF / DOCX，上传只保存简历，不触发 AI 分析）。
 */

/** 后端 ResumeAnalysisResult.ExperienceItem（company 必填，其余可空） */
export interface ResumeExperience {
  company: string
  position?: string | null
  duration?: string | null
  description?: string | null
}

/** 后端 ResumeAnalysisResult.ProjectItem（name 必填，其余可空） */
export interface ResumeProject {
  name: string
  description?: string | null
  responsibilities?: string[] | null
  techStack?: string[] | null
  highlights?: string[] | null
}

/** 后端 ResumeAnalysisResult.EvidenceItem（skill 必填，detail 可空） */
export interface ResumeEvidence {
  skill: string
  detail?: string | null
}

/** 后端 ResumeAnalysisResult */
export interface ResumeAnalysisResult {
  summary: string
  skills: string[]
  experiences: ResumeExperience[]
  projects: ResumeProject[]
  evidence: ResumeEvidence[]
}

/** 后端 ResumeAnalysisVO */
export interface ResumeAnalysis {
  id: number
  resumeId: number
  /** 0分析中 1分析成功 2分析失败 */
  status: number
  analysisResult: ResumeAnalysisResult
  modelName: string
  createTime: string
}

/** 后端 ResumeDetailVO（创建响应中 latestAnalysis 恒为 null，详情接口才携带） */
export interface ResumeDetail {
  id: number
  userId: number
  content: string
  createTime: string
  updateTime: string
  latestAnalysis: ResumeAnalysis | null
}

/** 后端 ResumeVO（列表项：无标题字段、不含原文） */
export interface ResumeListItem {
  id: number
  userId: number
  createTime: string
  updateTime: string
}

/** 创建简历（后端：POST /resumes；归属用户由后端认证上下文决定，不由前端传入） */
export function createResume(params: { content: string }): Promise<ResumeDetail> {
  return http.post<ResumeDetail>('/resumes', params)
}

/**
 * 上传简历文件（后端：POST /resumes/upload，multipart/form-data，字段名 file）。
 * 上传只保存提取后的文本，不自动触发 AI 分析（分析仍由 analyzeResume 触发）；
 * 响应结构与 createResume 一致（latestAnalysis 为 null）。
 */
export function uploadResume(file: File): Promise<ResumeDetail> {
  const formData = new FormData()
  formData.append('file', file)
  // 不手动设置 Content-Type：axios 对 FormData 会自动生成带 boundary 的 multipart 请求头
  return http.post<ResumeDetail>('/resumes/upload', formData)
}

/** 当前用户简历列表（后端：GET /resumes，id 倒序，返回当前登录用户的数据） */
export function listResumes(): Promise<ResumeListItem[]> {
  return http.get<ResumeListItem[]>('/resumes')
}

/** 简历详情（后端：GET /resumes/{id}，含 latestAnalysis） */
export function getResume(id: number): Promise<ResumeDetail> {
  return http.get<ResumeDetail>(`/resumes/${id}`)
}

/** 触发 AI 分析（后端：POST /resumes/{id}/analyze，同步阻塞，最长约 120s） */
export function analyzeResume(id: number): Promise<ResumeAnalysis> {
  return http.post<ResumeAnalysis>(`/resumes/${id}/analyze`)
}

/** 查询最新分析结果（后端：GET /resumes/{id}/analysis；从未分析时返回 null，不是失败） */
export function getResumeAnalysis(id: number): Promise<ResumeAnalysis | null> {
  return http.get<ResumeAnalysis | null>(`/resumes/${id}/analysis`)
}
