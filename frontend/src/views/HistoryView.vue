<template>
  <div class="history-page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>历史面试</span>
          <el-button size="small" :icon="Refresh" circle @click="loadList" />
        </div>
      </template>

      <el-table v-loading="loading" :data="sessions" empty-text="暂无面试记录">
        <el-table-column label="ID" prop="id" width="80" />
        <el-table-column label="岗位" min-width="180">
          <template #default="{ row }">{{ row.jdTitle ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="sessionStatusTagType(row.status)" size="small">
              {{ sessionStatusText(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="回答轮数" width="100" prop="answeredCount" />
        <el-table-column label="总分" width="90">
          <template #default="{ row }">
            <span v-if="row.score != null" class="score-text">{{ row.score }}</span>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="结束时间" width="170">
          <template #default="{ row }">{{ formatTime(row.endTime) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status !== 'END'"
              link
              type="primary"
              @click="router.push({ path: '/interviews', query: { sessionId: String(row.id) } })"
            >
              继续面试
            </el-button>
            <el-button
              v-if="row.status === 'END'"
              link
              type="primary"
              @click="router.push({ path: '/reports', query: { sessionId: String(row.id) } })"
            >
              查看报告
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Refresh } from '@element-plus/icons-vue'
import { listSessions, type InterviewSession } from '../api/interview'
import { sessionStatusTagType, sessionStatusText } from '../status'

const router = useRouter()

const loading = ref(false)
const sessions = ref<InterviewSession[]>([])

function formatTime(value?: string | null): string {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '-'
}

async function loadList() {
  loading.value = true
  try {
    sessions.value = await listSessions()
  } catch {
    // 错误提示由全局拦截器统一弹出
  } finally {
    loading.value = false
  }
}

onMounted(loadList)
</script>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.score-text {
  font-weight: 600;
  color: #409eff;
}
</style>
