/**
 * 业务状态 → 中文文案 / Element Plus Tag 类型 的集中映射。
 * 面试、历史、报告、薄弱点、练习页面共用，避免各处重复 switch。
 */

type TagType = 'info' | 'warning' | 'success' | 'danger' | 'primary'

/** 面试会话状态：INIT / WAIT_ANSWER / FOLLOW_UP / SWITCH / END */
export function sessionStatusText(status: string): string {
  switch (status) {
    case 'INIT':
      return '未开始'
    case 'WAIT_ANSWER':
      return '等待回答'
    case 'FOLLOW_UP':
      return '待追问'
    case 'SWITCH':
      return '待切换'
    case 'END':
      return '已结束'
    default:
      return status || '-'
  }
}

export function sessionStatusTagType(status: string): TagType {
  switch (status) {
    case 'INIT':
      return 'info'
    case 'WAIT_ANSWER':
      return 'primary'
    case 'FOLLOW_UP':
    case 'SWITCH':
      return 'warning'
    case 'END':
      return 'success'
    default:
      return 'info'
  }
}

/** 薄弱点状态：ACTIVE / IMPROVING / CLOSED */
export function weakPointStatusText(status: string): string {
  switch (status) {
    case 'ACTIVE':
      return '活跃'
    case 'IMPROVING':
      return '改善中'
    case 'CLOSED':
      return '已关闭'
    default:
      return status || '-'
  }
}

export function weakPointStatusTagType(status: string): TagType {
  switch (status) {
    case 'ACTIVE':
      return 'danger'
    case 'IMPROVING':
      return 'warning'
    case 'CLOSED':
      return 'success'
    default:
      return 'info'
  }
}

/** 薄弱点类型：CONCEPT / DEPTH / PROJECT_PRACTICE / COMMUNICATION */
export function weaknessTypeText(type: string): string {
  switch (type) {
    case 'CONCEPT':
      return '概念不熟'
    case 'DEPTH':
      return '原理深度不足'
    case 'PROJECT_PRACTICE':
      return '项目实践不足'
    case 'COMMUNICATION':
      return '表达问题'
    default:
      return type || '-'
  }
}

/** 练习题类型：CONCEPT / PRINCIPLE / SCENARIO */
export function questionTypeText(type: string): string {
  switch (type) {
    case 'CONCEPT':
      return '概念题'
    case 'PRINCIPLE':
      return '原理题'
    case 'SCENARIO':
      return '场景题'
    default:
      return type || '-'
  }
}

/** 证据充分性：INSUFFICIENT / PARTIAL / SUFFICIENT */
export function evidenceSufficiencyText(sufficiency: string): string {
  switch (sufficiency) {
    case 'INSUFFICIENT':
      return '证据不足'
    case 'PARTIAL':
      return '证据部分充分'
    case 'SUFFICIENT':
      return '证据充分'
    default:
      return sufficiency || '-'
  }
}

export function evidenceSufficiencyTagType(sufficiency: string): TagType {
  switch (sufficiency) {
    case 'INSUFFICIENT':
      return 'danger'
    case 'PARTIAL':
      return 'warning'
    case 'SUFFICIENT':
      return 'success'
    default:
      return 'info'
  }
}
