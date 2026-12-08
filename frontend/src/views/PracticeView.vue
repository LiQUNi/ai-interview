<template>
  <div class="practice-page">
    <el-card class="weak-list-card">
      <template #header><span>选择薄弱点</span></template>
      <el-table
        :data="weakPoints"
        size="small"
        highlight-current-row
        :current-row-key="selectedWeakPoint?.id"
        empty-text="暂无薄弱点，先完成面试并生成报告"
        @current-change="(row: WeakPoint | null) => row && selectWeakPoint(row)"
      >
        <el-table-column label="技能" prop="skill" min-width="100" />
        <el-table-column label="类型" width="110">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ weaknessTypeText(row.weaknessType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="weakPointStatusTagType(row.status)" size="small">
              {{ weakPointStatusText(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card v-if="selectedWeakPoint" class="question-card" v-loading="loading">
      <template #header>
        <div class="question-header">
          <span>练习：{{ selectedWeakPoint.skill }}（{{ weaknessTypeText(selectedWeakPoint.weaknessType) }}）</span>
          <el-button
            v-if="!questions.length"
            type="primary"
            :loading="loading"
            @click="generate"
          >
            生成练习题
          </el-button>
        </div>
      </template>

      <el-empty
        v-if="!questions.length && !loading"
        description="尚未生成练习，点击「生成练习题」由 AI 生成概念 / 原理 / 场景三类题目"
        :image-size="80"
      />

      <div v-else class="question-list">
        <div v-for="question in questions" :key="question.id" class="question-item">
          <div class="question-head">
            <el-tag size="small" :type="questionTypeTagType(question.questionType)">
              {{ questionTypeText(question.questionType) }}
            </el-tag>
            <span class="question-title">{{ question.title }}</span>
          </div>
          <div class="question-content">{{ question.questionContent }}</div>
          <div class="question-goal">
            <span class="goal-label">训练目标：</span>{{ question.trainingGoal }}
          </div>
          <el-collapse v-if="question.referenceAnswerPoints?.length">
            <el-collapse-item :title="`参考要点（${question.referenceAnswerPoints.length} 条）`">
              <ul class="plain-list">
                <li v-for="(point, i) in question.referenceAnswerPoints" :key="i">{{ point }}</li>
              </ul>
            </el-collapse-item>
          </el-collapse>
        </div>
      </div>
    </el-card>
    <el-card v-else class="question-card">
      <el-empty description="从左侧选择一个薄弱点生成针对性练习" :image-size="100" />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { listWeakPoints, type WeakPoint } from '../api/weakPoint'
import { generatePracticeQuestions, getPracticeQuestions, type PracticeQuestion } from '../api/practice'
import { questionTypeText, weakPointStatusTagType, weakPointStatusText, weaknessTypeText } from '../status'

const route = useRoute()

const weakPoints = ref<WeakPoint[]>([])
const selectedWeakPoint = ref<WeakPoint | null>(null)
const questions = ref<PracticeQuestion[]>([])
const loading = ref(false)

function questionTypeTagType(type: string): 'info' | 'warning' | 'success' | 'danger' | 'primary' {
  switch (type) {
    case 'CONCEPT':
      return 'info'
    case 'PRINCIPLE':
      return 'warning'
    case 'SCENARIO':
      return 'primary'
    default:
      return 'info'
  }
}

async function loadWeakPoints() {
  try {
    weakPoints.value = await listWeakPoints()
    const id = Number(route.query.weakPointId)
    if (id) {
      const target = weakPoints.value.find((wp) => wp.id === id)
      if (target) {
        await selectWeakPoint(target)
        return
      }
    }
    // 默认选中第一个非关闭薄弱点
    const firstOpen = weakPoints.value.find((wp) => wp.status !== 'CLOSED')
    if (firstOpen) {
      await selectWeakPoint(firstOpen)
    }
  } catch {
    // 错误提示由全局拦截器统一弹出
  }
}

async function selectWeakPoint(weakPoint: WeakPoint) {
  selectedWeakPoint.value = weakPoint
  loading.value = true
  try {
    // 未生成时后端返回空数组，不是失败
    questions.value = await getPracticeQuestions(weakPoint.id)
  } catch {
    questions.value = []
  } finally {
    loading.value = false
  }
}

async function generate() {
  if (!selectedWeakPoint.value) return
  loading.value = true
  try {
    questions.value = await generatePracticeQuestions(selectedWeakPoint.value.id)
    ElMessage.success('练习题生成完成')
  } catch {
    // 失败保留页面状态，错误提示由拦截器统一弹出
  } finally {
    loading.value = false
  }
}

onMounted(loadWeakPoints)
</script>

<style scoped>
.practice-page {
  display: grid;
  grid-template-columns: 380px 1fr;
  gap: 16px;
  align-items: start;
}

@media (max-width: 1100px) {
  .practice-page {
    grid-template-columns: 1fr;
  }
}

.question-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.question-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.question-item {
  border: 1px solid #ebeef5;
  border-radius: 6px;
  padding: 14px 16px;
}

.question-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.question-title {
  font-weight: 600;
  color: #303133;
}

.question-content {
  line-height: 1.8;
  color: #303133;
  white-space: pre-wrap;
}

.question-goal {
  margin-top: 8px;
  font-size: 13px;
  color: #606266;
  line-height: 1.7;
}

.goal-label {
  font-weight: 600;
  color: #303133;
}

.plain-list {
  margin: 0;
  padding-left: 18px;
  line-height: 1.9;
  color: #606266;
  font-size: 13px;
}
</style>
