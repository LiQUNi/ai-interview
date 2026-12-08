<template>
  <div class="jd-page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>岗位列表</span>
          <el-button type="primary" @click="openCreateDialog">新建岗位</el-button>
        </div>
      </template>

      <el-table v-loading="listLoading" :data="jdList" empty-text="暂无岗位，请点击「新建岗位」创建">
        <el-table-column label="岗位名称" min-width="180">
          <template #default="{ row }">{{ row.latestVersion?.title ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="解析状态" width="110">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.latestVersion?.status)">{{ statusText(row.latestVersion?.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="180" prop="createTime" />
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">查看详情</el-button>
            <el-button link type="primary" :loading="analyzingId === row.id" @click="triggerAnalyze(row)">
              {{ row.latestVersion?.status === 2 ? '重新分析' : '开始分析' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 新建岗位 -->
    <el-dialog v-model="createVisible" title="新建岗位" width="640px" :close-on-click-modal="false">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-width="80px">
        <el-form-item label="岗位名称" prop="title">
          <el-input
            v-model="createForm.title"
            maxlength="100"
            show-word-limit
            placeholder="例如：Java后端开发工程师"
          />
        </el-form-item>
        <el-form-item label="岗位描述" prop="content">
          <el-input
            v-model="createForm.content"
            type="textarea"
            :rows="8"
            placeholder="粘贴岗位描述原文（JD），AI 将基于原文进行结构化解析"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="createLoading" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- 岗位详情与 AI 分析 -->
    <el-dialog v-model="detailVisible" title="岗位详情" width="720px">
      <template v-if="detail">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="岗位名称" :span="2">
            {{ detail.latestVersion?.title ?? '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="解析状态">
            <el-tag :type="statusTagType(detail.latestVersion?.status)" size="small">
              {{ statusText(detail.latestVersion?.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ detail.createTime }}</el-descriptions-item>
        </el-descriptions>

        <h3 class="section-title">岗位描述原文</h3>
        <div class="jd-content">{{ detail.latestVersion?.content ?? '-' }}</div>

        <h3 class="section-title">AI 分析结果</h3>
        <div v-if="analysisLoading" class="analysis-hint">正在加载分析结果...</div>
        <el-empty v-else-if="analysis === null" description="尚未分析" :image-size="70" />
        <div v-else class="analysis">
          <el-descriptions :column="2" border>
            <el-descriptions-item label="岗位">
              {{ analysis.analysisResult.position }}
            </el-descriptions-item>
            <el-descriptions-item label="级别">
              {{ analysis.analysisResult.positionLevel ?? '-' }}
            </el-descriptions-item>
          </el-descriptions>

          <h4 class="subsection-title">技能要求</h4>
          <el-table :data="analysis.analysisResult.skills" size="small" empty-text="暂无技能信息">
            <el-table-column prop="name" label="技能" min-width="140" />
            <el-table-column label="重要程度" width="120">
              <template #default="{ row }">
                <el-tag :type="importanceTagType(row.importance)" size="small">{{ row.importance }}</el-tag>
              </template>
            </el-table-column>
          </el-table>

          <h4 class="subsection-title">岗位要求</h4>
          <ul v-if="analysis.analysisResult.requirements?.length" class="plain-list">
            <li v-for="(item, index) in analysis.analysisResult.requirements" :key="index">{{ item }}</li>
          </ul>
          <span v-else class="empty-hint">暂无</span>

          <h4 class="subsection-title">面试考察方向</h4>
          <ul v-if="analysis.analysisResult.testDirections?.length" class="plain-list">
            <li v-for="(item, index) in analysis.analysisResult.testDirections" :key="index">{{ item }}</li>
          </ul>
          <span v-else class="empty-hint">暂无</span>
        </div>
      </template>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <el-button
          v-if="detail"
          type="primary"
          :loading="analyzingId === detail.id"
          @click="triggerAnalyze(detail)"
        >
          {{ analysis ? '重新分析' : '开始分析' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import {
  analyzeJd,
  createJd,
  getJdAnalysis,
  listJds,
  type JdAnalysis,
  type JobDescription,
} from '../api/jd'

// ==================== 列表 ====================

const listLoading = ref(false)
const jdList = ref<JobDescription[]>([])

async function loadList() {
  listLoading.value = true
  try {
    jdList.value = await listJds()
  } catch {
    // 错误提示由全局拦截器统一弹出，此处仅结束 Loading
  } finally {
    listLoading.value = false
  }
}

// ==================== 状态映射 ====================

function statusText(status?: number): string {
  switch (status) {
    case 0:
      return '待解析'
    case 1:
      return '解析中'
    case 2:
      return '解析完成'
    case 3:
      return '解析失败'
    default:
      return '-'
  }
}

function statusTagType(status?: number): 'info' | 'warning' | 'success' | 'danger' {
  switch (status) {
    case 1:
      return 'warning'
    case 2:
      return 'success'
    case 3:
      return 'danger'
    default:
      return 'info'
  }
}

function importanceTagType(importance: string): 'danger' | 'warning' | 'info' {
  if (importance === '高') return 'danger'
  if (importance === '中') return 'warning'
  return 'info'
}

// ==================== 新建 ====================

const createVisible = ref(false)
const createLoading = ref(false)
const createFormRef = ref<FormInstance>()
const createForm = reactive({ title: '', content: '' })

const createRules: FormRules = {
  title: [
    { required: true, message: '请输入岗位名称', trigger: 'blur' },
    { max: 100, message: '岗位名称不能超过 100 个字符', trigger: 'blur' },
  ],
  content: [{ required: true, message: '请输入岗位描述', trigger: 'blur' }],
}

function openCreateDialog() {
  createForm.title = ''
  createForm.content = ''
  createVisible.value = true
}

async function submitCreate() {
  const valid = await createFormRef.value?.validate().catch(() => false)
  if (!valid) return
  createLoading.value = true
  try {
    await createJd({ title: createForm.title, content: createForm.content })
    ElMessage.success('岗位创建成功')
    createVisible.value = false
    await loadList()
  } catch {
    // 失败时保留表单内容与弹窗，错误提示由拦截器统一弹出
  } finally {
    createLoading.value = false
  }
}

// ==================== 详情与分析 ====================

const detailVisible = ref(false)
const detail = ref<JobDescription | null>(null)
const analysis = ref<JdAnalysis | null>(null)
const analysisLoading = ref(false)

async function openDetail(row: JobDescription) {
  detail.value = row
  detailVisible.value = true
  await loadAnalysis(row.id)
}

async function loadAnalysis(jdId: number) {
  analysisLoading.value = true
  try {
    // 从未分析时后端返回 data: null，前端按"尚未分析"展示，不算失败
    analysis.value = await getJdAnalysis(jdId)
  } catch {
    analysis.value = null
  } finally {
    analysisLoading.value = false
  }
}

/** 触发 AI 分析（同步阻塞，最长约 120s），成功后刷新分析与列表 */
const analyzingId = ref<number | null>(null)

async function triggerAnalyze(row: JobDescription) {
  analyzingId.value = row.id
  try {
    await analyzeJd(row.id)
    ElMessage.success('AI 分析完成')
    if (detailVisible.value && detail.value?.id === row.id) {
      await loadAnalysis(row.id)
    }
    await loadList()
  } catch {
    // 失败时保留已输入内容与页面状态，错误提示由拦截器统一弹出
  } finally {
    analyzingId.value = null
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

.section-title {
  font-size: 15px;
  margin: 20px 0 10px;
}

.subsection-title {
  font-size: 14px;
  margin: 16px 0 8px;
}

.jd-content {
  white-space: pre-wrap;
  line-height: 1.8;
  color: #303133;
  background: #f5f7fa;
  border-radius: 4px;
  padding: 12px;
  max-height: 260px;
  overflow: auto;
}

.analysis-hint {
  color: #909399;
  font-size: 13px;
  padding: 16px 0;
}

.plain-list {
  margin: 0;
  padding-left: 20px;
  line-height: 1.9;
  color: #303133;
}

.empty-hint {
  color: #909399;
  font-size: 13px;
}
</style>
