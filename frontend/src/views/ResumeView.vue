<template>
  <div class="resume-page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>简历列表</span>
          <div>
            <el-button @click="loadList">刷新</el-button>
            <el-button type="primary" @click="openCreateDialog">新建简历</el-button>
            <el-button type="primary" @click="openUploadDialog">上传简历</el-button>
          </div>
        </div>
      </template>

      <el-table v-loading="listLoading" :data="resumeList" empty-text="暂无简历，请点击「新建简历」创建">
        <el-table-column label="简历编号" width="120">
          <template #default="{ row }">#{{ row.id }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="200" prop="createTime" />
        <el-table-column label="更新时间" width="200" prop="updateTime" />
        <el-table-column label="操作" min-width="200">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row.id)">查看详情</el-button>
            <el-button link type="primary" :loading="analyzingId === row.id" @click="triggerAnalyze(row.id)">
              开始分析
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 新建简历 -->
    <el-dialog v-model="createVisible" title="新建简历" width="640px" :close-on-click-modal="false">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-width="80px">
        <el-form-item label="简历内容" prop="content">
          <el-input
            v-model="createForm.content"
            type="textarea"
            :rows="12"
            placeholder="粘贴简历纯文本内容，AI 将基于原文进行结构化解析"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="createLoading" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- 上传简历文件 -->
    <el-dialog v-model="uploadVisible" title="上传简历" width="520px" :close-on-click-modal="false">
      <el-upload
        ref="uploadRef"
        drag
        :auto-upload="false"
        :limit="1"
        accept=".pdf,.docx"
        :disabled="uploadLoading"
        :on-change="handleUploadFileChange"
        :on-remove="handleUploadFileRemove"
        :on-exceed="handleUploadFileExceed"
      >
        <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
        <div class="el-upload__text">将简历文件拖到此处，或<em>点击选择文件</em></div>
        <template #tip>
          <div class="el-upload__tip">
            支持 PDF 和 Word（.docx）格式，文件大小不超过 10MB；上传仅保存简历，分析请在详情中手动开始
          </div>
        </template>
      </el-upload>
      <template #footer>
        <el-button @click="uploadVisible = false">取消</el-button>
        <el-button type="primary" :loading="uploadLoading" @click="submitUpload">上传</el-button>
      </template>
    </el-dialog>

    <!-- 简历详情与 AI 分析 -->
    <el-dialog v-model="detailVisible" title="简历详情" width="760px">
      <div v-if="detailLoading" class="detail-hint">正在加载简历详情...</div>
      <div v-else-if="detailLoadFailed" class="detail-failed">
        <p>简历详情加载失败，请重试。</p>
        <el-button type="primary" @click="retryLoadDetail">重试</el-button>
      </div>
      <template v-else-if="detail">
        <el-descriptions :column="3" border>
          <el-descriptions-item label="简历编号">#{{ detail.id }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ detail.createTime }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ detail.updateTime }}</el-descriptions-item>
        </el-descriptions>

        <h3 class="section-title">简历原文</h3>
        <div class="resume-content">{{ detail.content }}</div>

        <h3 class="section-title">AI 分析结果</h3>
        <div v-if="detail.latestAnalysis === null" class="not-analyzed">
          <el-empty description="该简历尚未完成分析" :image-size="70" />
          <div class="analyze-entry">
            <el-button type="primary" :loading="analyzingId === detail.id" @click="triggerAnalyze(detail.id)">
              开始分析
            </el-button>
          </div>
        </div>
        <div v-else class="analysis">
          <h4 class="subsection-title">候选人概述</h4>
          <p class="summary-text">{{ detail.latestAnalysis.analysisResult.summary ?? '-' }}</p>

          <h4 class="subsection-title">技术栈</h4>
          <div v-if="detail.latestAnalysis.analysisResult.skills?.length" class="skill-tags">
            <el-tag v-for="skill in detail.latestAnalysis.analysisResult.skills" :key="skill" class="skill-tag">
              {{ skill }}
            </el-tag>
          </div>
          <span v-else class="empty-hint">暂无</span>

          <h4 class="subsection-title">工作经历</h4>
          <el-empty
            v-if="!detail.latestAnalysis.analysisResult.experiences?.length"
            description="暂无"
            :image-size="40"
          />
          <el-card
            v-for="(exp, index) in detail.latestAnalysis.analysisResult.experiences"
            :key="index"
            class="item-card"
            shadow="never"
          >
            <div class="item-head">
              <span class="item-title">{{ exp.company ?? '-' }}</span>
              <span v-if="exp.position" class="item-sub">{{ exp.position }}</span>
              <span v-if="exp.duration" class="item-sub">{{ exp.duration }}</span>
            </div>
            <p v-if="exp.description" class="item-desc">{{ exp.description }}</p>
          </el-card>

          <h4 class="subsection-title">项目经历</h4>
          <el-empty
            v-if="!detail.latestAnalysis.analysisResult.projects?.length"
            description="暂无"
            :image-size="40"
          />
          <el-card
            v-for="(project, index) in detail.latestAnalysis.analysisResult.projects"
            :key="index"
            class="item-card"
            shadow="never"
          >
            <div class="item-head">
              <span class="item-title">{{ project.name ?? '-' }}</span>
            </div>
            <p v-if="project.description" class="item-desc">{{ project.description }}</p>
            <ul v-if="project.responsibilities?.length" class="plain-list">
              <li v-for="(item, rIndex) in project.responsibilities" :key="rIndex">{{ item }}</li>
            </ul>
            <div v-if="project.techStack?.length" class="skill-tags">
              <el-tag v-for="tech in project.techStack" :key="tech" size="small" class="skill-tag">
                {{ tech }}
              </el-tag>
            </div>
            <ul v-if="project.highlights?.length" class="plain-list">
              <li v-for="(item, hIndex) in project.highlights" :key="hIndex">{{ item }}</li>
            </ul>
          </el-card>

          <h4 class="subsection-title">能力证据</h4>
          <el-empty
            v-if="!detail.latestAnalysis.analysisResult.evidence?.length"
            description="暂无"
            :image-size="40"
          />
          <el-card
            v-for="(ev, index) in detail.latestAnalysis.analysisResult.evidence"
            :key="index"
            class="item-card"
            shadow="never"
          >
            <div class="item-head">
              <span class="item-title">{{ ev.skill ?? '-' }}</span>
            </div>
            <p v-if="ev.detail" class="item-desc">{{ ev.detail }}</p>
          </el-card>
        </div>
      </template>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <el-button
          v-if="detail && !detailLoading && !detailLoadFailed"
          type="primary"
          :loading="analyzingId === detail.id"
          @click="triggerAnalyze(detail.id)"
        >
          {{ detail.latestAnalysis ? '重新分析' : '开始分析' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules, type UploadFile, type UploadInstance } from 'element-plus'
import { UploadFilled } from '@element-plus/icons-vue'
import {
  analyzeResume,
  createResume,
  getResume,
  listResumes,
  uploadResume,
  type ResumeDetail,
  type ResumeListItem,
} from '../api/resume'

// ==================== 列表 ====================

const listLoading = ref(false)
const resumeList = ref<ResumeListItem[]>([])

async function loadList() {
  listLoading.value = true
  try {
    resumeList.value = await listResumes()
  } catch {
    // 错误提示由全局拦截器统一弹出
  } finally {
    listLoading.value = false
  }
}

// ==================== 新建 ====================

const createVisible = ref(false)
const createLoading = ref(false)
const createFormRef = ref<FormInstance>()
const createForm = reactive({ content: '' })

const createRules: FormRules = {
  content: [
    {
      validator: (_rule, value: string, callback) => {
        if (!value || value.trim().length === 0) {
          callback(new Error('请输入简历内容'))
        } else {
          callback()
        }
      },
      trigger: 'blur',
    },
  ],
}

function openCreateDialog() {
  createForm.content = ''
  createVisible.value = true
}

async function submitCreate() {
  const valid = await createFormRef.value?.validate().catch(() => false)
  if (!valid) return
  createLoading.value = true
  try {
    const created = await createResume({ content: createForm.content.trim() })
    ElMessage.success('简历创建成功')
    createVisible.value = false
    await loadList()
    // 创建响应中 latestAnalysis 恒为 null，打开详情时重新查询获取完整数据
    await openDetail(created.id)
  } catch {
    // 失败时保留弹窗与已输入内容，错误提示由拦截器统一弹出
  } finally {
    createLoading.value = false
  }
}

// ==================== 上传 ====================

const uploadVisible = ref(false)
const uploadLoading = ref(false)
const uploadRef = ref<UploadInstance>()
const selectedFile = ref<File | null>(null)

/** 与后端 spring.servlet.multipart.max-file-size=10MB 对齐的客户端上限（仅体验优化，非安全边界） */
const MAX_UPLOAD_SIZE = 10 * 1024 * 1024
/** 与后端类型白名单对齐的扩展名（服务端按文件实际内容检测，才是最终校验依据） */
const ALLOWED_UPLOAD_EXTENSIONS = ['.pdf', '.docx']

function openUploadDialog() {
  selectedFile.value = null
  uploadLoading.value = false
  uploadRef.value?.clearFiles()
  uploadVisible.value = true
}

function isAllowedUploadFile(file: File): boolean {
  const name = file.name.toLowerCase()
  if (!ALLOWED_UPLOAD_EXTENSIONS.some((ext) => name.endsWith(ext))) {
    ElMessage.warning('仅支持 PDF 和 Word(.docx) 格式的文件')
    return false
  }
  if (file.size > MAX_UPLOAD_SIZE) {
    ElMessage.warning('文件大小不能超过 10MB')
    return false
  }
  return true
}

function handleUploadFileChange(uploadFile: UploadFile) {
  const file = uploadFile.raw
  if (!file) return
  if (!isAllowedUploadFile(file)) {
    // 客户端预检失败：从列表移除，避免误提交（服务端内容检测仍是最终依据）
    uploadRef.value?.clearFiles()
    return
  }
  selectedFile.value = file
}

function handleUploadFileRemove() {
  selectedFile.value = null
}

function handleUploadFileExceed() {
  ElMessage.warning('一次只能上传一个文件，请先移除已选文件')
}

async function submitUpload() {
  if (!selectedFile.value) {
    ElMessage.warning('请先选择简历文件')
    return
  }
  uploadLoading.value = true
  try {
    const created = await uploadResume(selectedFile.value)
    ElMessage.success('简历上传成功')
    uploadVisible.value = false
    await loadList()
    // 与新建流程一致：打开详情展示提取文本，分析由用户手动开始
    await openDetail(created.id)
  } catch {
    // 失败：保留弹窗与已选文件，便于调整后重试；错误提示由拦截器统一弹出
  } finally {
    uploadLoading.value = false
  }
}

// ==================== 详情 ====================

const detailVisible = ref(false)
const detailLoading = ref(false)
const detailLoadFailed = ref(false)
const detail = ref<ResumeDetail | null>(null)
/** 当前详情对应的简历编号（详情加载失败重试时使用） */
const currentDetailId = ref<number | null>(null)

async function openDetail(resumeId: number) {
  currentDetailId.value = resumeId
  detail.value = null
  detailLoadFailed.value = false
  detailVisible.value = true
  await loadDetail()
}

async function retryLoadDetail() {
  detailLoadFailed.value = false
  await loadDetail()
}

async function loadDetail() {
  if (currentDetailId.value === null) return
  detailLoading.value = true
  detailLoadFailed.value = false
  try {
    detail.value = await getResume(currentDetailId.value)
  } catch {
    // 加载失败：展示明确提示并允许重试；错误提示由拦截器统一弹出
    detailLoadFailed.value = true
  } finally {
    detailLoading.value = false
  }
}

// ==================== AI 分析 ====================

const analyzingId = ref<number | null>(null)

async function triggerAnalyze(resumeId: number) {
  analyzingId.value = resumeId
  try {
    await analyzeResume(resumeId)
    ElMessage.success('简历分析完成')
    if (detailVisible.value && detail.value?.id === resumeId) {
      await loadDetail()
    }
    await loadList()
  } catch {
    // 失败：保留当前详情与原文，可重新分析；错误提示由拦截器统一弹出。
    // 后端不保存失败记录，页面重新加载后仍显示"尚未完成分析"。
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

.detail-hint {
  color: #909399;
  font-size: 13px;
  padding: 16px 0;
  text-align: center;
}

.detail-failed {
  text-align: center;
  padding: 16px 0;
  color: #606266;
}

.resume-content {
  white-space: pre-wrap;
  line-height: 1.8;
  color: #303133;
  background: #f5f7fa;
  border-radius: 4px;
  padding: 12px;
  max-height: 240px;
  overflow: auto;
}

.not-analyzed {
  text-align: center;
}

.analyze-entry {
  margin-top: -8px;
}

.summary-text {
  color: #303133;
  line-height: 1.8;
  margin: 0;
}

.skill-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.skill-tag {
  cursor: default;
}

.item-card {
  margin-bottom: 8px;
}

.item-head {
  display: flex;
  align-items: baseline;
  gap: 12px;
  flex-wrap: wrap;
}

.item-title {
  font-weight: 600;
  color: #303133;
}

.item-sub {
  color: #909399;
  font-size: 13px;
}

.item-desc {
  color: #606266;
  line-height: 1.7;
  margin: 6px 0 0;
}

.plain-list {
  margin: 6px 0 0;
  padding-left: 20px;
  line-height: 1.8;
  color: #606266;
}

.empty-hint {
  color: #909399;
  font-size: 13px;
}
</style>
