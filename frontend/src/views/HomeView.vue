<template>
  <div class="home">
    <!-- 统计概览 -->
    <div class="stat-grid">
      <el-card class="stat-card">
        <div class="stat-value">{{ sessions.length }}</div>
        <div class="stat-label">面试总数</div>
      </el-card>
      <el-card class="stat-card">
        <div class="stat-value">{{ endedCount }}</div>
        <div class="stat-label">已完成面试</div>
      </el-card>
      <el-card class="stat-card">
        <div class="stat-value">{{ avgScore ?? '-' }}</div>
        <div class="stat-label">平均得分（已完成）</div>
      </el-card>
      <el-card class="stat-card">
        <div class="stat-value">{{ activeWeakPoints.length }}</div>
        <div class="stat-label">活跃薄弱点</div>
      </el-card>
    </div>

    <div class="main-grid">
      <!-- 最近面试 -->
      <el-card>
        <template #header>
          <div class="card-header">
            <span>最近面试</span>
            <el-button link type="primary" @click="router.push('/history')">全部历史 →</el-button>
          </div>
        </template>
        <el-table :data="recentSessions" size="small" empty-text="暂无面试记录，点击右上角开始第一场面试">
          <el-table-column label="岗位" min-width="160">
            <template #default="{ row }">{{ row.jdTitle ?? `面试 #${row.id}` }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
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
          <el-table-column label="时间" width="160">
            <template #default="{ row }">{{ formatTime(row.createTime) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="90">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                size="small"
                @click="
                  router.push({
                    path: row.status === 'END' ? '/reports' : '/interviews',
                    query: { sessionId: String(row.id) },
                  })
                "
              >
                {{ row.status === 'END' ? '报告' : '继续' }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <!-- 活跃薄弱点 -->
      <el-card>
        <template #header>
          <div class="card-header">
            <span>活跃薄弱点</span>
            <el-button link type="primary" @click="router.push('/weak-points')">全部薄弱点 →</el-button>
          </div>
        </template>
        <el-table :data="activeWeakPoints" size="small" empty-text="暂无活跃薄弱点">
          <el-table-column label="技能" prop="skill" min-width="120" />
          <el-table-column label="类型" width="120">
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ weaknessTypeText(row.weaknessType) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                size="small"
                @click="router.push({ path: '/practice', query: { weakPointId: String(row.id) } })"
              >
                去练习
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </div>

    <!-- 快速入口 -->
    <el-card>
      <template #header><span>快速开始</span></template>
      <div class="quick-actions">
        <el-button type="primary" @click="router.push('/interviews')">开始模拟面试</el-button>
        <el-button @click="router.push('/job-descriptions')">管理岗位 JD</el-button>
        <el-button @click="router.push('/resumes')">管理简历</el-button>
        <el-button @click="router.push('/history')">查看面试历史</el-button>
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { listSessions, type InterviewSession } from '../api/interview'
import { listWeakPoints, type WeakPoint } from '../api/weakPoint'
import { sessionStatusTagType, sessionStatusText, weaknessTypeText } from '../status'

const router = useRouter()

const sessions = ref<InterviewSession[]>([])
const weakPoints = ref<WeakPoint[]>([])

const endedCount = computed(() => sessions.value.filter((session) => session.status === 'END').length)

const avgScore = computed(() => {
  const scored = sessions.value
    .filter((session) => session.score != null)
    .map((session) => Number(session.score))
  if (!scored.length) return null
  return (scored.reduce((sum, value) => sum + value, 0) / scored.length).toFixed(2)
})

const recentSessions = computed(() => sessions.value.slice(0, 5))

const activeWeakPoints = computed(() => weakPoints.value.filter((wp) => wp.status !== 'CLOSED').slice(0, 5))

function formatTime(value?: string | null): string {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '-'
}

onMounted(async () => {
  try {
    ;[sessions.value, weakPoints.value] = await Promise.all([
      listSessions(),
      listWeakPoints(),
    ])
  } catch {
    // 错误提示由全局拦截器统一弹出
  }
})
</script>

<style scoped>
.home {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
}

@media (max-width: 900px) {
  .stat-grid {
    grid-template-columns: repeat(2, 1fr);
  }
}

.stat-card {
  text-align: center;
}

.stat-value {
  font-size: 32px;
  font-weight: 700;
  color: #409eff;
}

.stat-label {
  margin-top: 4px;
  font-size: 13px;
  color: #909399;
}

.main-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}

@media (max-width: 1100px) {
  .main-grid {
    grid-template-columns: 1fr;
  }
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.score-text {
  font-weight: 600;
  color: #409eff;
}

.quick-actions {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}
</style>
