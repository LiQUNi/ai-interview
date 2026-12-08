import { http } from './request'

/**
 * 面试会话相关接口与类型定义（与后端 DTO / VO 对齐）。
 * 后端路径：/interview-sessions。
 */

/** 后端 InterviewSessionVO */
export interface InterviewSession {
  id: number
  userId: number
  jdVersionId: number
  /** 关联 JD 版本标题（后端联查填充，详情接口可能为空） */
  jdTitle?: string | null
  resumeId: number
  /** INIT / WAIT_ANSWER / FOLLOW_UP / SWITCH / END */
  status: string
  currentSkill?: string | null
  /** 总分（报告生成时回填，null = 尚未生成报告） */
  score?: number | null
  /** 报告生成状态：0未生成 / 1生成中 / 2已生成 / 3生成失败 */
  reportStatus?: number | null
  /** 报告生成失败安全摘要（reportStatus=3 时非空） */
  reportErrorMessage?: string | null
  createTime: string
  endTime?: string | null
  answeredCount?: number | null
  analyzedSkills?: string[] | null
}

/** 后端 InterviewMessageVO */
export interface InterviewMessage {
  id: number
  sessionId: number
  /** AI / USER */
  role: string
  /** QUESTION / ANSWER / ANALYSIS */
  messageType: string
  skill?: string | null
  level?: string | null
  content: string
  /** 结构化附加数据：问题元信息 / 回答分析结果 */
  structuredData: Record<string, unknown> | null
  createTime: string
}

/** 后端 AnswerAnalysisResult（structuredData 的实际结构） */
export interface AnswerAnalysis {
  currentSkill: string
  /** L1-L5 */
  capabilityLevel: string
  answerSummary: string
  evidence?: string[] | null
  /** INSUFFICIENT / PARTIAL / SUFFICIENT */
  evidenceSufficiency: string
  strengths?: string[] | null
  gaps?: string[] | null
  /** FOLLOW_UP / SWITCH / END（AI 下一步动作的唯一来源） */
  suggestedNextAction: string
  followUpDirection?: string | null
  nextSkill?: string | null
  nextLevel?: string | null
}

/** 后端 SubmitAnswerResultVO */
export interface SubmitAnswerResult {
  sessionId: number
  /** FOLLOW_UP / SWITCH / END */
  status: string
  analysis: AnswerAnalysis
}

/** 创建会话（后端：POST /interview-sessions，需 JD 与简历均已完成 AI 解析；归属用户由后端认证上下文决定） */
export function createSession(params: {
  jdVersionId: number
  resumeId: number
}): Promise<InterviewSession> {
  return http.post<InterviewSession>('/interview-sessions', params)
}

/** 当前用户会话列表（后端：GET /interview-sessions，id 倒序，返回当前登录用户的数据） */
export function listSessions(): Promise<InterviewSession[]> {
  return http.get<InterviewSession[]>('/interview-sessions')
}

/** 会话状态（后端：GET /interview-sessions/{id}） */
export function getSession(id: number): Promise<InterviewSession> {
  return http.get<InterviewSession>(`/interview-sessions/${id}`)
}

/** 开始面试，返回首题（后端：POST /interview-sessions/{id}/start，同步阻塞，最长约 120s） */
export function startSession(id: number): Promise<InterviewMessage> {
  return http.post<InterviewMessage>(`/interview-sessions/${id}/start`)
}

/** 提交回答，返回结构化分析与下一步状态（后端：POST /interview-sessions/{id}/answers） */
export function submitAnswer(id: number, content: string): Promise<SubmitAnswerResult> {
  return http.post<SubmitAnswerResult>(`/interview-sessions/${id}/answers`, { content })
}

/** 生成下一题（后端：POST /interview-sessions/{id}/next-question，仅 FOLLOW_UP / SWITCH 状态） */
export function nextQuestion(id: number): Promise<InterviewMessage> {
  return http.post<InterviewMessage>(`/interview-sessions/${id}/next-question`)
}

/** 手动结束面试（后端：POST /interview-sessions/{id}/end） */
export function endSession(id: number): Promise<InterviewSession> {
  return http.post<InterviewSession>(`/interview-sessions/${id}/end`)
}

/** 消息历史（后端：GET /interview-sessions/{id}/messages，按时间顺序） */
export function getMessages(id: number): Promise<InterviewMessage[]> {
  return http.get<InterviewMessage[]>(`/interview-sessions/${id}/messages`)
}
