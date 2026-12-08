<template>
  <div class="interview-page">
    <!-- 顶部：开始新面试 + 进行中的面试 -->
    <div class="top-area">
      <el-card class="new-card">
        <template #header><span>开始新面试</span></template>
        <el-form label-width="70px">
          <el-form-item label="岗位">
            <el-select
              v-model="createForm.jdVersionId"
              placeholder="选择已完成 AI 解析的岗位"
              style="width: 100%"
              :disabled="creating"
            >
              <el-option
                v-for="jd in analyzedJds"
                :key="jd.latestVersion!.id"
                :label="jd.latestVersion!.title"
                :value="jd.latestVersion!.id"
              />
            </el-select>
            <div v-if="jdList.length && !analyzedJds.length" class="form-tip">
              暂无可面试岗位，请先在「岗位管理」中完成 AI 解析
            </div>
          </el-form-item>
          <el-form-item label="简历">
            <el-select
              v-model="createForm.resumeId"
              placeholder="选择已完成 AI 解析的简历"
              style="width: 100%"
              :disabled="creating"
            >
              <el-option
                v-for="resume in resumeList"
                :key="resume.id"
                :label="`简历 #${resume.id}（${formatTime(resume.createTime)}）`"
                :value="resume.id"
              />
            </el-select>
            <div v-if="!resumeList.length" class="form-tip">
              暂无简历，请先在「简历管理」中创建并完成 AI 解析
            </div>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              :loading="creating"
              :disabled="!createForm.jdVersionId || !createForm.resumeId"
              @click="createAndStart"
            >
              创建并开始面试
            </el-button>
            <span v-if="creating" class="form-tip">AI 正在出第一道题，最长约 2 分钟，请耐心等待…</span>
          </el-form-item>
        </el-form>
      </el-card>

      <el-card class="ongoing-card">
        <template #header><span>进行中的面试</span></template>
        <el-table
          :data="ongoingSessions"
          size="small"
          empty-text="暂无进行中的面试"
          @row-click="(row: InterviewSession) => continueSession(row)"
        >
          <el-table-column label="岗位" min-width="150">
            <template #default="{ row }">{{ row.jdTitle ?? `面试 #${row.id}` }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="sessionStatusTagType(row.status)" size="small">
                {{ sessionStatusText(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="已答" width="60" prop="answeredCount" />
          <el-table-column label="操作" width="80">
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click.stop="continueSession(row)">继续</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </div>

    <!-- 面试对话 -->
    <el-card class="chat-card" v-loading="sessionLoading">
      <template #header>
        <div class="chat-header">
          <div class="chat-title">
            <span class="chat-label">面试对话</span>
            <template v-if="currentSession">
              <el-tag :type="sessionStatusTagType(currentSession.status)" size="small">
                {{ sessionStatusText(currentSession.status) }}
              </el-tag>
              <span class="chat-jd">{{ currentSession.jdTitle ?? `面试 #${currentSession.id}` }}</span>
            </template>
          </div>
          <div v-if="currentSession">
            <el-button
              v-if="!isEnded && currentSession.status !== 'INIT'"
              type="danger"
              plain
              size="small"
              :loading="ending"
              @click="confirmEnd"
            >
              结束面试
            </el-button>
            <el-button
              v-if="isEnded"
              type="primary"
              size="small"
              :loading="reportLoading"
              @click="goReport"
            >
              查看 / 生成评估报告
            </el-button>
          </div>
        </div>
      </template>

      <template v-if="currentSession">
        <div ref="messageAreaRef" class="message-area">
          <el-empty
            v-if="currentSession.status === 'INIT' && !messages.length"
            description="面试已创建，点击下方按钮开始面试"
            :image-size="80"
          />
          <div v-for="message in messages" :key="message.id" class="message-item">
            <!-- 问题消息 -->
            <div v-if="message.messageType === 'QUESTION'" class="message-question">
              <div class="msg-meta">
                <el-tag size="small" effect="plain">{{ message.skill ?? '综合' }}</el-tag>
                <el-tag v-if="message.level" size="small" effect="plain" type="warning">{{ message.level }}</el-tag>
                <span class="msg-time">{{ formatTime(message.createTime) }}</span>
              </div>
              <div class="bubble bubble-ai">{{ message.content }}</div>
            </div>

            <!-- 用户回答消息 -->
            <div v-else-if="message.messageType === 'ANSWER'" class="message-answer">
              <div class="bubble bubble-user">{{ message.content }}</div>
              <div class="msg-time msg-time-right">{{ formatTime(message.createTime) }}</div>
            </div>

            <!-- 分析消息 -->
            <div v-else-if="message.messageType === 'ANALYSIS'" class="message-analysis">
              <el-collapse>
                <el-collapse-item name="analysis">
                  <template #title>
                    <div class="analysis-title">
                      <el-icon><View /></el-icon>
                      <span>回答分析</span>
                      <el-tag v-if="analysisOf(message)?.capabilityLevel" size="small" type="warning" effect="plain">
                        {{ analysisOf(message)?.capabilityLevel }}
                      </el-tag>
                      <el-tag
                        v-if="analysisOf(message)?.evidenceSufficiency"
                        size="small"
                        :type="evidenceSufficiencyTagType(analysisOf(message)?.evidenceSufficiency ?? '')"
                      >
                        {{ evidenceSufficiencyText(analysisOf(message)?.evidenceSufficiency ?? '') }}
                      </el-tag>
                    </div>
                  </template>
                  <div class="analysis-body">
                    <p class="analysis-summary">{{ message.content }}</p>
                    <div v-if="analysisOf(message)?.strengths?.length" class="analysis-block">
                      <div class="analysis-label label-good">亮点</div>
                      <ul class="mini-list">
                        <li v-for="(item, i) in analysisOf(message)?.strengths" :key="i">{{ item }}</li>
                      </ul>
                    </div>
                    <div v-if="analysisOf(message)?.gaps?.length" class="analysis-block">
                      <div class="analysis-label label-gap">缺口</div>
                      <ul class="mini-list">
                        <li v-for="(item, i) in analysisOf(message)?.gaps" :key="i">{{ item }}</li>
                      </ul>
                    </div>
                    <div v-if="analysisOf(message)?.followUpDirection" class="analysis-block">
                      <div class="analysis-label">追问方向</div>
                      <span>{{ analysisOf(message)?.followUpDirection }}</span>
                    </div>
                    <div v-if="analysisOf(message)?.nextSkill" class="analysis-block">
                      <div class="analysis-label">切换技能</div>
                      <el-tag size="small">{{ analysisOf(message)?.nextSkill }}</el-tag>
                    </div>
                  </div>
                </el-collapse-item>
              </el-collapse>
            </div>
          </div>
        </div>

        <!-- 底部操作区 -->
        <div class="chat-footer">
          <!-- INIT：开始面试 -->
          <div v-if="currentSession.status === 'INIT'" class="footer-center">
            <el-button type="primary" :loading="starting" @click="startInterview">开始面试</el-button>
            <span v-if="starting" class="form-tip">AI 正在出第一道题，最长约 2 分钟…</span>
          </div>
          <!-- WAIT_ANSWER：回答输入 -->
          <div v-else-if="currentSession.status === 'WAIT_ANSWER'" class="footer-answer">
            <el-input
              v-model="answerInput"
              type="textarea"
              :rows="3"
              maxlength="2000"
              placeholder="输入你的回答（按 Ctrl+Enter 提交）"
              :disabled="submitting"
              @keydown.ctrl.enter="submit"
            />
            <el-button type="primary" :loading="submitting" :disabled="!answerInput.trim()" @click="submit">
              提交回答
            </el-button>
            <span v-if="submitting" class="form-tip">AI 正在分析回答，最长约 2 分钟…</span>
          </div>
          <!-- FOLLOW_UP / SWITCH：生成下一题 -->
          <div v-else-if="currentSession.status === 'FOLLOW_UP' || currentSession.status === 'SWITCH'" class="footer-center">
            <el-button type="primary" :loading="nextLoading" @click="next">
              {{ currentSession.status === 'SWITCH' ? '生成下一题（已切换技能）' : '生成下一题（继续追问）' }}
            </el-button>
            <span v-if="nextLoading" class="form-tip">AI 正在出题，最长约 2 分钟…</span>
          </div>
          <!-- END：结束提示 -->
          <div v-else class="footer-center end-hint">
            面试已结束，共回答 {{ currentSession.answeredCount ?? messages.filter((m) => m.messageType === 'ANSWER').length }} 轮，
            可生成评估报告查看结果。
          </div>
        </div>
      </template>
      <el-empty v-else description="选择岗位与简历开始一场模拟面试" :image-size="100" />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { View } from '@element-plus/icons-vue'
import { listJds, type JobDescription } from '../api/jd'
import { listResumes, type ResumeListItem } from '../api/resume'
import {
  createSession,
  endSession,
  getMessages,
  getSession,
  listSessions,
  nextQuestion,
  startSession,
  submitAnswer,
  type AnswerAnalysis,
  type InterviewMessage,
  type InterviewSession,
} from '../api/interview'
import {
  evidenceSufficiencyTagType,
  evidenceSufficiencyText,
  sessionStatusTagType,
  sessionStatusText,
} from '../status'

const route = useRoute()
const router = useRouter()

function formatTime(value?: string | null): string {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '-'
}

// ==================== 可选岗位 / 简历 ====================

const jdList = ref<JobDescription[]>([])
const resumeList = ref<ResumeListItem[]>([])
const createForm = reactive<{ jdVersionId: number | null; resumeId: number | null }>({
  jdVersionId: null,
  resumeId: null,
})

/** 仅已完成 AI 解析的岗位可面试（status 2 = 解析完成） */
const analyzedJds = computed(() => jdList.value.filter((jd) => jd.latestVersion?.status === 2))

async function loadOptions() {
  try {
    ;[jdList.value, resumeList.value] = await Promise.all([
      listJds(),
      listResumes(),
    ])
  } catch {
    // 错误提示由全局拦截器统一弹出
  }
}

// ==================== 进行中的面试列表 ====================

const ongoingSessions = ref<InterviewSession[]>([])

async function loadOngoing() {
  try {
    const all = await listSessions()
    ongoingSessions.value = all.filter((session) => session.status !== 'END')
  } catch {
    ongoingSessions.value = []
  }
}

// ==================== 会话与消息 ====================

const currentSession = ref<InterviewSession | null>(null)
const messages = ref<InterviewMessage[]>([])
const messageAreaRef = ref<HTMLElement>()
const sessionLoading = ref(false)

const isEnded = computed(() => currentSession.value?.status === 'END')

async function loadSession(id: number) {
  sessionLoading.value = true
  try {
    currentSession.value = await getSession(id)
    messages.value = await getMessages(id)
    scrollToBottom()
  } catch {
    // 会话不存在等错误已由拦截器提示
  } finally {
    sessionLoading.value = false
  }
}

/** 操作成功后刷新会话状态与消息，保证界面与后端一致 */
async function refreshSession() {
  if (!currentSession.value) return
  await loadSession(currentSession.value.id)
}

function scrollToBottom() {
  nextTick(() => {
    if (messageAreaRef.value) {
      messageAreaRef.value.scrollTop = messageAreaRef.value.scrollHeight
    }
  })
}

// ==================== 开始新面试 ====================

const creating = ref(false)
const starting = ref(false)

async function createAndStart() {
  if (!createForm.jdVersionId || !createForm.resumeId) return
  creating.value = true
  try {
    const session = await createSession({
      jdVersionId: createForm.jdVersionId,
      resumeId: createForm.resumeId,
    })
    currentSession.value = session
    await startInterview()
    ElMessage.success('面试已开始，请回答第一道题')
  } catch {
    // 失败保留选择，错误提示由拦截器统一弹出
  } finally {
    creating.value = false
  }
}

async function startInterview() {
  if (!currentSession.value) return
  starting.value = true
  try {
    await startSession(currentSession.value.id)
    await refreshSession()
  } catch {
    // 错误提示由拦截器统一弹出；会话仍停留在 INIT 可重试
  } finally {
    starting.value = false
  }
}

function continueSession(row: InterviewSession) {
  currentSession.value = row
  loadSession(row.id)
}

// ==================== 回答 / 下一题 / 结束 ====================

const answerInput = ref('')
const submitting = ref(false)
const nextLoading = ref(false)
const ending = ref(false)
const reportLoading = ref(false)

async function submit() {
  if (!currentSession.value || !answerInput.value.trim()) return
  submitting.value = true
  try {
    const result = await submitAnswer(currentSession.value.id, answerInput.value.trim())
    answerInput.value = ''
    await refreshSession()
    if (result.status === 'END') {
      ElMessage.success('面试已结束，可生成评估报告')
    } else {
      ElMessage.success('回答分析完成')
    }
  } catch {
    // 失败保留输入内容，可重试
  } finally {
    submitting.value = false
  }
}

async function next() {
  if (!currentSession.value) return
  nextLoading.value = true
  try {
    await nextQuestion(currentSession.value.id)
    await refreshSession()
    ElMessage.success('已生成下一题')
  } catch {
    // 错误提示由拦截器统一弹出
  } finally {
    nextLoading.value = false
  }
}

async function confirmEnd() {
  if (!currentSession.value) return
  try {
    await ElMessageBox.confirm('确定提前结束本场面试吗？结束后可生成评估报告。', '结束面试', {
      confirmButtonText: '结束面试',
      cancelButtonText: '继续面试',
      type: 'warning',
    })
  } catch {
    return
  }
  ending.value = true
  try {
    await endSession(currentSession.value.id)
    await refreshSession()
    ElMessage.success('面试已结束')
  } catch {
    // 错误提示由拦截器统一弹出
  } finally {
    ending.value = false
  }
}

async function goReport() {
  if (!currentSession.value) return
  router.push({ path: '/reports', query: { sessionId: String(currentSession.value.id) } })
}

// ==================== 分析消息渲染辅助 ====================

function analysisOf(message: InterviewMessage): AnswerAnalysis | null {
  return (message.structuredData as unknown as AnswerAnalysis) ?? null
}

onMounted(async () => {
  await Promise.all([loadOptions(), loadOngoing()])
  const sessionId = Number(route.query.sessionId)
  if (sessionId) {
    await loadSession(sessionId)
  }
})
</script>

<style scoped>
.interview-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.top-area {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}

@media (max-width: 1100px) {
  .top-area {
    grid-template-columns: 1fr;
  }
}

.form-tip {
  font-size: 12px;
  color: #909399;
  margin-left: 8px;
}

.chat-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.chat-title {
  display: flex;
  align-items: center;
  gap: 8px;
}

.chat-label {
  font-weight: 600;
  color: #303133;
}

.chat-jd {
  font-size: 13px;
  color: #606266;
}

.message-area {
  height: 420px;
  overflow-y: auto;
  padding: 8px 4px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.message-item {
  display: flex;
  flex-direction: column;
}

.message-answer {
  align-items: flex-end;
}

.msg-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}

.msg-time {
  font-size: 12px;
  color: #c0c4cc;
  margin-left: auto;
}

.msg-time-right {
  margin: 4px 2px 0 0;
}

.bubble {
  max-width: 78%;
  border-radius: 8px;
  padding: 10px 14px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}

.bubble-ai {
  background: #ecf5ff;
  color: #303133;
  border: 1px solid #d9ecff;
}

.bubble-user {
  background: #f0f9eb;
  color: #303133;
  border: 1px solid #e1f3d8;
}

.message-analysis {
  max-width: 86%;
}

.analysis-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: #606266;
}

.analysis-body {
  padding: 4px 8px;
}

.analysis-summary {
  margin: 4px 0 10px;
  line-height: 1.7;
  color: #303133;
}

.analysis-block {
  margin-bottom: 10px;
  line-height: 1.7;
  color: #606266;
  font-size: 13px;
}

.analysis-label {
  font-weight: 600;
  color: #303133;
  margin-bottom: 2px;
}

.label-good {
  color: #67c23a;
}

.label-gap {
  color: #e6a23c;
}

.mini-list {
  margin: 0;
  padding-left: 18px;
}

.chat-footer {
  margin-top: 12px;
  border-top: 1px solid #ebeef5;
  padding-top: 12px;
}

.footer-center {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
}

.footer-answer {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 8px;
}

.end-hint {
  color: #67c23a;
  font-size: 13px;
}

:deep(.ongoing-card .el-table__row) {
  cursor: pointer;
}
</style>
