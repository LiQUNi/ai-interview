import { http, type HttpRequestConfig } from './request'

/**
 * 评估报告相关接口与类型定义（与后端 VO 对齐）。
 * 后端路径：/interview-sessions/{id}/report、/interview-sessions/{id}/report/status、
 * /interview-sessions/{id}/scores。
 */

/** 后端 SessionReportVO.DimensionScoreVO（dimension: technicalDepth / problemSolving / projectAuthenticity / communication / jdFit） */
export interface DimensionScore {
  dimension: string
  score: number
  explanation: string
}

/** 后端 SessionReportVO.SkillPerformanceVO */
export interface SkillPerformance {
  skill: string
  score: number
  comment?: string | null
}

/** 后端 SessionReportVO.JdMatchVO */
export interface JdMatch {
  score: number
  comment?: string | null
}

/**
 * 后端 SessionReportVO.CoverageVO：技能覆盖摘要。
 *
 * 语义提醒（审计 F-02）：
 * - 只统计 JD 中 importance 为「高」的技能；
 * - 覆盖来自有效的「问题→回答→分析」三元组，INSUFFICIENT 的回答同样计入覆盖，
 *   因此「已覆盖」≠「已掌握」，前端不得把覆盖状态渲染成能力结论；
 * - 历史报告（该字段上线前生成）为 null，必须显示「历史报告未记录」，
 *   不能当成「已全部覆盖」。
 */
export interface ReportCoverage {
  requiredHighSkills: string[]
  coveredHighSkills: string[]
  uncoveredHighSkills: string[]
  coveredSkills: string[]
  validAnswerCount?: number | null
  complete?: boolean | null
}

/**
 * 后端 SessionReportVO.WeaknessSourceVO：弱项 → 来源消息追溯。
 *
 * 语义提醒（第四组 F11-1 / F11-3）：
 * - weakness 由 AI 按 Prompt 规则 11「原文照抄 weaknesses 中某一条」生成；
 *   **后端只校验来源消息归属，不校验该文本是否属于 weaknesses**——
 *   因此展示前如需依赖"它一定对应报告里某条弱项"，必须自行按文本匹配过滤；
 * - sourceMessageIds 只包含后端校验通过的消息（属于当前用户、当前 session，
 *   且链路为 QUESTION→ANSWER→ANALYSIS，并且该回答存在评分）；
 * - 后端只保留有效来源，部分无效的会被剔除，全部无效的整条被丢弃；
 * - 历史报告（该字段上线前生成）为 null，不能当成「无来源」；
 * - **前端展示暂缓（F11-3）**：本组只保证接口兼容，页面不渲染该字段。
 */
export interface WeaknessSource {
  weakness: string
  sourceMessageIds: number[]
}

/** 后端 SessionReportVO */
export interface SessionReport {
  sessionId: number
  userId: number
  totalScore: number
  dimensionScores: DimensionScore[]
  skillPerformance: SkillPerformance[]
  jdMatch: JdMatch
  overallComment: string
  strengths: string[]
  weaknesses: string[]
  suggestions: string[]
  evidenceRefs: number[]
  coverage?: ReportCoverage | null
  /** 弱项来源追溯；历史报告为 null，新报告即使无有效来源也会返回空数组 */
  weaknessSources?: WeaknessSource[] | null
  createTime: string
  updateTime: string
}

/** 后端 AnswerScoreVO（单题评分，messageId 可追溯到 ANALYSIS 消息） */
export interface AnswerScore {
  id: number
  sessionId: number
  messageId: number
  skill: string
  capabilityLevel?: string | null
  score: number
  /**
   * 评分证据置信度（0–1）。
   *
   * 语义提醒（第四组 F14-1 / F14-2）：
   * - 只表示"这条评分所依据的回答证据是否充分"，**不表示候选人是否掌握该技能**；
   * - 不参与总分、能力等级、弱项判定与练习推荐的计算，后端仅原样存储与返回；
   * - 证据不足（INSUFFICIENT 或证据为空）的回答通常给出较低值（建议 ≤ 0.5），
   *   因此低 confidence ≠ 低分，前端不得据此推断能力或改变任何结论；
   * - 展示名统一为「评分证据置信度」，不要简写为「置信度」。
   */
  confidence?: number | null
  reasoning?: string | null
  strengths: string[]
  weaknesses: string[]
  evidence: string[]
  createTime: string
}

/** 后端 SessionReportStatusVO（生成接口与状态查询接口共用） */
export interface SessionReportStatus {
  sessionId: number
  /** 0未生成 / 1生成中 / 2已生成 / 3生成失败 */
  reportStatus: 0 | 1 | 2 | 3
  /** 失败安全摘要（status=3 时非空） */
  reportErrorMessage?: string | null
  /** 完整报告（status=2 时非空） */
  report?: SessionReport | null
}

/** 生成报告（后端：POST /interview-sessions/{id}/report，异步认领，幂等，仅 END 会话；不再同步等待模型完成） */
export function generateReport(sessionId: number): Promise<SessionReportStatus> {
  return http.post<SessionReportStatus>(`/interview-sessions/${sessionId}/report`)
}

/** 查询报告生成任务状态（后端：GET /interview-sessions/{id}/report/status，前端轮询用；silent=true 静默轮询） */
export function getReportStatus(sessionId: number, config?: HttpRequestConfig): Promise<SessionReportStatus> {
  return http.get<SessionReportStatus>(`/interview-sessions/${sessionId}/report/status`, config)
}

/** 查询报告（后端：GET /interview-sessions/{id}/report；未生成时业务报错） */
export function getReport(sessionId: number): Promise<SessionReport> {
  return http.get<SessionReport>(`/interview-sessions/${sessionId}/report`)
}

/** 单题评分列表（后端：GET /interview-sessions/{id}/scores；未生成报告时返回空数组） */
export function getScores(sessionId: number): Promise<AnswerScore[]> {
  return http.get<AnswerScore[]>(`/interview-sessions/${sessionId}/scores`)
}
