import { http } from './request'

/**
 * 针对性练习相关接口与类型定义（与后端 VO 对齐）。
 * 后端路径：/weak-points/{id}/practice-questions。
 */

/** 后端 PracticeQuestionVO */
export interface PracticeQuestion {
  id: number
  weakPointId: number
  userId: number
  /** CONCEPT / PRINCIPLE / SCENARIO */
  questionType: string
  title: string
  questionContent: string
  trainingGoal: string
  referenceAnswerPoints: string[]
  createTime: string
  updateTime: string
}

/** 生成练习题（后端：POST /weak-points/{id}/practice-questions，幂等整组生成，最长约 120s） */
export function generatePracticeQuestions(weakPointId: number): Promise<PracticeQuestion[]> {
  return http.post<PracticeQuestion[]>(`/weak-points/${weakPointId}/practice-questions`)
}

/** 查询练习题（后端：GET /weak-points/{id}/practice-questions；未生成时返回空数组） */
export function getPracticeQuestions(weakPointId: number): Promise<PracticeQuestion[]> {
  return http.get<PracticeQuestion[]>(`/weak-points/${weakPointId}/practice-questions`)
}
