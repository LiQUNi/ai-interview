<template>
  <div class="weak-point-page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>长期薄弱点</span>
          <el-radio-group v-model="statusFilter" size="small" @change="loadList">
            <el-radio-button value="">全部</el-radio-button>
            <el-radio-button value="ACTIVE">活跃</el-radio-button>
            <el-radio-button value="IMPROVING">改善中</el-radio-button>
            <el-radio-button value="CLOSED">已关闭</el-radio-button>
          </el-radio-group>
        </div>
      </template>

      <div class="weak-point-note">
        长期薄弱点由跨场次评分累计得出：同一技能累计 2 次低分后创建，连续 3 次高分后关闭。
        它与单场报告里的「本场弱项」不是同一概念——后者只反映那一场面试的 AI 综合评估，不参与累计。
      </div>

      <el-table v-loading="loading" :data="weakPoints" empty-text="暂无薄弱点记录">
        <el-table-column type="expand">
          <template #default="{ row }">
            <div class="expand-body">
              <p class="expand-block">
                <span class="expand-label">描述：</span>{{ row.description || '-' }}
              </p>
              <p class="expand-block">
                <span class="expand-label">证据摘要：</span>{{ row.evidenceSummary || '-' }}
              </p>
              <p class="expand-block" v-if="row.closeTime">
                <span class="expand-label">关闭时间：</span>{{ formatTime(row.closeTime) }}
              </p>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="技能" prop="skill" min-width="140" />
        <el-table-column label="类型" width="130">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ weaknessTypeText(row.weaknessType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="weakPointStatusTagType(row.status)" size="small">
              {{ weakPointStatusText(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="低分次数" width="90" prop="lowScoreCount" />
        <el-table-column label="高分次数" width="90" prop="highScoreCount" />
        <el-table-column label="连续通过" width="90" prop="consecutivePassCount" />
        <el-table-column label="最近得分" width="90">
          <template #default="{ row }">{{ row.lastScoreValue ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatTime(row.updateTime) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :disabled="row.status === 'CLOSED'"
              @click="goPractice(row)"
            >
              针对性练习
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
import { listWeakPoints, type WeakPoint } from '../api/weakPoint'
import { weakPointStatusTagType, weakPointStatusText, weaknessTypeText } from '../status'

const router = useRouter()

const loading = ref(false)
const weakPoints = ref<WeakPoint[]>([])
const statusFilter = ref('')

function formatTime(value?: string | null): string {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '-'
}

async function loadList() {
  loading.value = true
  try {
    weakPoints.value = await listWeakPoints(statusFilter.value || undefined)
  } catch {
    // 错误提示由全局拦截器统一弹出
  } finally {
    loading.value = false
  }
}

function goPractice(row: WeakPoint) {
  router.push({ path: '/practice', query: { weakPointId: String(row.id) } })
}

onMounted(loadList)
</script>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

/* 长期薄弱点说明：与报告页「本场弱项」明确区分，避免两个概念被混用 */
.weak-point-note {
  margin-bottom: 12px;
  padding: 8px 12px;
  background: #f4f4f5;
  border-radius: 4px;
  font-size: 12px;
  line-height: 1.7;
  color: #909399;
}

.expand-body {
  padding: 0 24px;
  color: #606266;
  font-size: 13px;
}

.expand-block {
  margin: 6px 0;
  line-height: 1.7;
}

.expand-label {
  font-weight: 600;
  color: #303133;
}
</style>
