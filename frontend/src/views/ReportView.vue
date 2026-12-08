<template>
  <div class="report-page">
    <el-card class="session-list-card">
      <template #header><span>面试会话</span></template>
      <el-table
        :data="sessions"
        size="small"
        highlight-current-row
        :current-row-key="currentSessionId"
        empty-text="暂无面试记录，请先在「模拟面试」中完成一场面试"
        @current-change="(row: InterviewSession | null) => row && selectSession(row)"
      >
        <el-table-column label="岗位" min-width="140">
          <template #default="{ row }">{{ row.jdTitle ?? `面试 #${row.id}` }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="sessionStatusTagType(row.status)" size="small">
              {{ sessionStatusText(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="得分" width="80">
          <template #default="{ row }">
            <span v-if="row.score != null" class="score-text">{{ row.score }}</span>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'END' && row.score == null && row.reportStatus !== 1"
              link
              type="primary"
              size="small"
              @click="generate(row)"
            >
              生成报告
            </el-button>
            <span v-else-if="row.status === 'END' && row.score == null && row.reportStatus === 1" class="muted-text">
              生成中…
            </span>
            <el-button v-else-if="row.score != null" link type="primary" size="small" @click="selectSession(row)">
              查看报告
            </el-button>
            <span v-else class="muted-text">未结束</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card v-if="selectedSession" class="report-card" v-loading="reportLoading">
      <template #header>
        <div class="report-header">
          <span>评估报告：{{ selectedSession.jdTitle ?? `面试 #${selectedSession.id}` }}</span>
          <el-button
            v-if="selectedSession.status === 'END' && !report && reportStatus !== 1"
            type="primary"
            :loading="reportLoading"
            @click="generate(selectedSession)"
          >
            {{ reportStatus === 3 ? '重新生成报告' : '生成报告' }}
          </el-button>
        </div>
      </template>

      <template v-if="report">
        <!-- 总分 -->
        <div class="total-area">
          <div class="total-score">
            <span class="total-value">{{ report.totalScore }}</span>
            <span class="total-label">总分</span>
          </div>
          <div class="total-comment">{{ report.overallComment }}</div>
        </div>

        <!-- 五维度评分 -->
        <h3 class="section-title">五维度评分</h3>
        <div class="dimension-list">
          <div v-for="dim in report.dimensionScores" :key="dim.dimension" class="dimension-item">
            <div class="dimension-head">
              <span class="dimension-name">{{ dimensionText(dim.dimension) }}</span>
              <span class="dimension-score">{{ dim.score }}</span>
            </div>
            <el-progress
              :percentage="toPercent(dim.score)"
              :color="scoreColor(dim.score)"
              :stroke-width="10"
              :show-text="false"
            />
            <div class="dimension-explanation">{{ dim.explanation }}</div>
          </div>
        </div>

        <!-- 技能表现与 JD 匹配 -->
        <h3 class="section-title">技能表现与 JD 匹配</h3>
        <el-table :data="skillRows" size="small" empty-text="暂无技能评分">
          <el-table-column label="技能" prop="skill" min-width="120" />
          <el-table-column label="得分" width="90">
            <template #default="{ row }">{{ row.score }}</template>
          </el-table-column>
          <el-table-column label="评价" prop="comment" min-width="200" />
        </el-table>
        <div v-if="report.jdMatch" class="jd-match">
          <span class="dimension-name">JD 匹配度</span>
          <span class="dimension-score">{{ report.jdMatch.score }}</span>
          <span class="jd-match-comment">{{ report.jdMatch.comment }}</span>
        </div>

        <!-- 技能覆盖（与面试结束判定同一口径：只统计 JD 中的高重要度技能，覆盖来自有效三元组） -->
        <h3 class="section-title">技能覆盖</h3>
        <div v-if="report.coverage" class="coverage-block">
          <div class="coverage-head">
            <el-tag :type="report.coverage.complete ? 'success' : 'warning'" size="small">
              {{ report.coverage.complete ? '已覆盖全部高重要度技能' : '存在未覆盖的高重要度技能' }}
            </el-tag>
            <span class="muted-text">有效回答 {{ report.coverage.validAnswerCount ?? 0 }} 次</span>
          </div>
          <div class="coverage-row">
            <span class="coverage-label">已覆盖</span>
            <el-tag
              v-for="skill in report.coverage.coveredHighSkills"
              :key="'covered-' + skill"
              size="small"
              type="success"
              class="coverage-tag"
            >
              {{ skill }}
            </el-tag>
            <span v-if="!report.coverage.coveredHighSkills?.length" class="muted-text">无</span>
          </div>
          <div class="coverage-row">
            <span class="coverage-label">未覆盖</span>
            <el-tag
              v-for="skill in report.coverage.uncoveredHighSkills"
              :key="'uncovered-' + skill"
              size="small"
              type="info"
              class="coverage-tag"
            >
              {{ skill }}
            </el-tag>
            <span v-if="!report.coverage.uncoveredHighSkills?.length" class="muted-text">无</span>
          </div>
          <div class="muted-text coverage-note">
            「已覆盖」表示该技能已形成有效的「问题 → 回答 → 分析」记录，不代表能力已达标；证据不足的回答同样计入覆盖。
          </div>
        </div>
        <el-empty v-else description="历史报告未记录技能覆盖信息" :image-size="60" />

        <!-- 评价详情 -->
        <h3 class="section-title">评价详情</h3>
        <el-row :gutter="16">
          <el-col :span="8">
            <div class="eval-block">
              <div class="eval-title label-good">优势</div>
              <ul class="plain-list">
                <li v-for="(item, i) in report.strengths" :key="i">{{ item }}</li>
              </ul>
              <span v-if="!report.strengths?.length" class="muted-text">暂无</span>
            </div>
          </el-col>
          <el-col :span="8">
            <div class="eval-block">
              <div class="eval-title label-gap">本场弱项</div>
              <ul class="plain-list">
                <li v-for="(item, i) in report.weaknesses" :key="i">{{ item }}</li>
              </ul>
              <span v-if="!report.weaknesses?.length" class="muted-text">暂无</span>
              <div class="muted-text weakness-note">
                本场弱项由 AI 针对本次面试综合评估得出，只反映这一场的表现；
                跨场次累计的「长期薄弱点」请见「薄弱点」页。
              </div>
            </div>
          </el-col>
          <el-col :span="8">
            <div class="eval-block">
              <div class="eval-title">建议</div>
              <ul class="plain-list">
                <li v-for="(item, i) in report.suggestions" :key="i">{{ item }}</li>
              </ul>
              <span v-if="!report.suggestions?.length" class="muted-text">暂无</span>
            </div>
          </el-col>
        </el-row>

        <!-- 逐题评分 -->
        <h3 class="section-title">逐题评分</h3>
        <el-table :data="scores" size="small" empty-text="暂无单题评分">
          <el-table-column label="技能" prop="skill" width="120" />
          <el-table-column label="层级" prop="capabilityLevel" width="80" />
          <el-table-column label="得分" width="80">
            <template #default="{ row }">{{ row.score }}</template>
          </el-table-column>
          <el-table-column width="130">
            <template #header>
              <el-tooltip
                content="表示 AI 对本题评分依据充分程度的判断，不代表用户对该知识点的实际掌握程度，也不等同于本题得分。"
                placement="top"
              >
                <span class="th-help">评分证据置信度</span>
              </el-tooltip>
            </template>
            <template #default="{ row }">{{ row.confidence }}</template>
          </el-table-column>
          <el-table-column label="评分理由" prop="reasoning" min-width="240" />
        </el-table>
      </template>

      <!-- 未生成报告：按任务状态渲染（生成中 / 失败 / 未生成） -->
      <template v-else>
        <el-alert
          v-if="reportStatus === 1"
          class="report-status-alert"
          type="info"
          :closable="false"
          show-icon
          title="正在生成报告"
          description="AI 正在评估整场面试，通常需要 1-5 分钟。页面每 3 秒自动刷新进度，也可稍后重新进入本页查看。"
        />
        <el-alert
          v-else-if="reportStatus === 3"
          class="report-status-alert"
          type="error"
          :closable="false"
          show-icon
          title="报告生成失败"
          :description="reportErrorMessage || '请稍后重试'"
        />
        <el-empty v-else description="该会话尚未生成报告" :image-size="80" />
      </template>
    </el-card>
    <el-card v-else class="report-card">
      <el-empty description="从左侧选择一场面试查看报告" :image-size="100" />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { listSessions, type InterviewSession } from '../api/interview'
import {
  generateReport,
  getReport,
  getReportStatus,
  getScores,
  type AnswerScore,
  type SessionReport,
  type SessionReportStatus,
} from '../api/report'
import { sessionStatusTagType, sessionStatusText } from '../status'

const route = useRoute()

// ==================== 轮询配置 ====================
/** 生成中状态轮询间隔（毫秒） */
const POLL_INTERVAL_MS = 3000
/** 前端最大等待时长（毫秒）：达到后停止轮询提示稍后查看，不取消后台任务、不伪造状态 */
const POLL_MAX_MS = 10 * 60 * 1000
/** 连续查询失败上限：达到后停止轮询并提示（网络错误等） */
const POLL_MAX_CONSECUTIVE_FAILURES = 5

const sessions = ref<InterviewSession[]>([])
const selectedSession = ref<InterviewSession | null>(null)
const report = ref<SessionReport | null>(null)
const scores = ref<AnswerScore[]>([])
const reportLoading = ref(false)
/** 选中会话的报告任务状态（0未生成 / 1生成中 / 2已生成 / 3生成失败） */
const reportStatus = ref<number>(0)
/** 报告生成失败安全摘要（status=3 时非空） */
const reportErrorMessage = ref<string | null>(null)

const currentSessionId = computed(() => selectedSession.value?.id)

// ==================== 轮询器（单例 + 会话归属防串） ====================
let pollTimer: ReturnType<typeof setTimeout> | null = null
let pollSessionId: number | null = null
let pollFailures = 0

/** 停止当前轮询（页面卸载 / 切换会话 / 状态落定时调用） */
function stopPolling() {
  if (pollTimer != null) {
    clearTimeout(pollTimer)
    pollTimer = null
  }
  pollSessionId = null
  pollFailures = 0
}

/**
 * 启动轮询：每隔 3 秒查询一次报告任务状态。
 * 2 已生成 → 停止并展示报告；3 失败 → 停止并展示失败提示；0/1 → 继续轮询。
 * 达到最大等待时长或连续失败上限 → 停止并提示（不伪造状态、不自动重复提交）。
 * 每个回调先校验会话归属，旧会话的轮询结果不会污染当前页面。
 */
function startPolling(sessionId: number) {
  stopPolling()
  pollSessionId = sessionId
  const startedAt = Date.now()

  const tick = async () => {
    if (pollSessionId !== sessionId) {
      return // 已切换会话或页面卸载
    }
    let status: SessionReportStatus | null = null
    try {
      status = await getReportStatus(sessionId, { silent: true })
    } catch {
      pollFailures += 1
    }
    if (pollSessionId !== sessionId) {
      return // 响应返回时页面已切换，丢弃结果
    }
    if (status) {
      pollFailures = 0
      reportStatus.value = status.reportStatus
      reportErrorMessage.value = status.reportErrorMessage ?? null
      if (status.reportStatus === 2) {
        stopPolling()
        report.value = status.report ?? null
        ElMessage.success('报告生成成功')
        loadScores(sessionId)
        loadSessions()
        return
      }
      if (status.reportStatus === 3) {
        stopPolling()
        ElMessage.warning(status.reportErrorMessage || '报告生成失败，请稍后重试')
        loadSessions()
        return
      }
    }
    if (Date.now() - startedAt >= POLL_MAX_MS) {
      stopPolling()
      ElMessage.warning('报告生成时间较长，请稍后重新进入本页查看')
      return
    }
    if (pollFailures >= POLL_MAX_CONSECUTIVE_FAILURES) {
      stopPolling()
      ElMessage.warning('报告状态查询失败，请稍后重新进入本页查看')
      return
    }
    pollTimer = setTimeout(tick, POLL_INTERVAL_MS)
  }

  pollTimer = setTimeout(tick, POLL_INTERVAL_MS)
}

function dimensionText(dimension: string): string {
  const map: Record<string, string> = {
    technicalDepth: '技术深度',
    problemSolving: '问题解决',
    projectAuthenticity: '项目真实性',
    communication: '沟通表达',
    jdFit: 'JD 匹配',
  }
  return map[dimension] ?? dimension
}

/** 五维度 0-10 分 → 进度条 0-100 */
function toPercent(score: number): number {
  return Math.round(Number(score) * 10)
}

function scoreColor(score: number): string {
  const value = Number(score)
  if (value >= 7) return '#67c23a'
  if (value >= 5) return '#e6a23c'
  return '#f56c6c'
}

/** 技能表现 + JD 匹配合成一个表格（JD 匹配单独展示） */
const skillRows = computed(() => report.value?.skillPerformance ?? [])

async function loadSessions() {
  try {
    sessions.value = await listSessions()
  } catch {
    // 错误提示由全局拦截器统一弹出
  }
}

async function loadScores(sessionId: number) {
  try {
    scores.value = await getScores(sessionId)
  } catch {
    scores.value = []
  }
}

async function loadReportData(session: InterviewSession) {
  reportLoading.value = true
  try {
    // 未生成报告时后端返回业务错误，按"未生成"处理（不算失败）
    try {
      report.value = await getReport(session.id)
    } catch {
      report.value = null
    }
    scores.value = await getScores(session.id)
  } catch {
    scores.value = []
  } finally {
    reportLoading.value = false
  }
}

/**
 * 重新进入页面 / 切换会话时按后端真实状态恢复展示：
 * 列表数据可能滞后于后台任务，一律以状态查询接口为准——
 * 生成中 → 恢复轮询；已生成 → 直接展示；失败 → 展示失败提示。
 */
async function resumeStatusByQuery(sessionId: number) {
  try {
    const status = await getReportStatus(sessionId, { silent: true })
    if (selectedSession.value?.id !== sessionId) {
      return
    }
    reportStatus.value = status.reportStatus
    reportErrorMessage.value = status.reportErrorMessage ?? null
    if (status.reportStatus === 2) {
      report.value = status.report ?? null
      loadScores(sessionId)
    } else if (status.reportStatus === 1) {
      startPolling(sessionId)
    }
  } catch {
    // 查询失败保持列表携带的状态展示，不打断用户
  }
}

function selectSession(session: InterviewSession) {
  stopPolling()
  selectedSession.value = session
  report.value = null
  scores.value = []
  reportErrorMessage.value = session.reportErrorMessage ?? null
  if (session.score != null) {
    reportStatus.value = 2
    loadReportData(session)
  } else {
    reportStatus.value = session.reportStatus ?? 0
    resumeStatusByQuery(session.id)
  }
}

async function generate(session: InterviewSession) {
  stopPolling()
  reportLoading.value = true
  try {
    // 生成请求立即返回任务状态，不再同步等待模型完成
    const status = await generateReport(session.id)
    selectedSession.value = session
    report.value = status.report ?? null
    scores.value = []
    reportStatus.value = status.reportStatus
    reportErrorMessage.value = status.reportErrorMessage ?? null
    if (status.reportStatus === 2 && status.report) {
      ElMessage.success('报告生成成功')
      loadScores(session.id)
      await loadSessions()
    } else if (status.reportStatus === 1) {
      // 生成任务已认领：进入轮询
      startPolling(session.id)
    } else if (status.reportStatus === 3) {
      ElMessage.warning(status.reportErrorMessage || '报告生成失败，请稍后重试')
    }
  } catch {
    // 失败保留页面状态，错误提示由拦截器统一弹出
  } finally {
    reportLoading.value = false
  }
}

onMounted(async () => {
  await loadSessions()
  const sessionId = Number(route.query.sessionId)
  if (sessionId) {
    const target = sessions.value.find((session) => session.id === sessionId)
    if (target) {
      selectSession(target)
    }
  }
})

onUnmounted(() => {
  // 页面卸载停止轮询，避免旧会话轮询结果污染其他页面
  stopPolling()
})
</script>

<style scoped>
.report-page {
  display: grid;
  grid-template-columns: 380px 1fr;
  gap: 16px;
  align-items: start;
}

@media (max-width: 1100px) {
  .report-page {
    grid-template-columns: 1fr;
  }
}

.report-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.score-text {
  font-weight: 600;
  color: #409eff;
}

.muted-text {
  font-size: 12px;
  color: #c0c4cc;
}

.report-status-alert {
  margin-bottom: 12px;
}

.total-area {
  display: flex;
  align-items: center;
  gap: 24px;
  padding: 8px 0 16px;
  border-bottom: 1px solid #ebeef5;
}

.total-score {
  display: flex;
  flex-direction: column;
  align-items: center;
  min-width: 120px;
}

.total-value {
  font-size: 40px;
  font-weight: 700;
  color: #409eff;
}

.total-label {
  font-size: 13px;
  color: #909399;
}

.total-comment {
  flex: 1;
  line-height: 1.8;
  color: #303133;
}

.section-title {
  font-size: 15px;
  margin: 20px 0 12px;
}

.dimension-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.dimension-head {
  display: flex;
  justify-content: space-between;
  margin-bottom: 4px;
}

.dimension-name {
  font-weight: 600;
  color: #303133;
}

.dimension-score {
  font-weight: 600;
  color: #409eff;
}

.dimension-explanation {
  font-size: 13px;
  color: #909399;
  margin-top: 4px;
  line-height: 1.6;
}

.jd-match {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-top: 12px;
}

.jd-match-comment {
  font-size: 13px;
  color: #909399;
}

.coverage-block {
  background: #f5f7fa;
  border-radius: 4px;
  padding: 12px;
}

.coverage-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
}

.coverage-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 6px;
}

.coverage-label {
  font-size: 13px;
  color: #606266;
  min-width: 52px;
}

.coverage-tag {
  margin-right: 2px;
}

.coverage-note {
  font-size: 12px;
  line-height: 1.6;
  margin-top: 4px;
}

/* 本场弱项说明：与"长期薄弱点"区分，需可读，故覆盖 .muted-text 的极浅灰 */
.weakness-note {
  color: #909399;
  line-height: 1.6;
  margin-top: 8px;
}

/* 表头术语提示：虚线下划线表示可悬停查看释义（评分证据置信度） */
.th-help {
  border-bottom: 1px dashed #909399;
  cursor: help;
}

.eval-block {
  background: #f5f7fa;
  border-radius: 4px;
  padding: 12px;
  min-height: 120px;
}

.eval-title {
  font-weight: 600;
  margin-bottom: 8px;
}

.label-good {
  color: #67c23a;
}

.label-gap {
  color: #e6a23c;
}

.plain-list {
  margin: 0;
  padding-left: 18px;
  line-height: 1.9;
  color: #303133;
  font-size: 13px;
}
</style>
