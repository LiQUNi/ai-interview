<template>
  <div class="login-page">
    <el-card class="login-card">
      <div class="login-title">AI 模拟面试与动态评估平台</div>
      <el-tabs v-model="activeTab" class="login-tabs">
        <el-tab-pane label="登录" name="login">
          <el-form
            ref="loginFormRef"
            :model="loginForm"
            :rules="loginRules"
            label-width="0"
            @keyup.enter="submitLogin"
          >
            <el-form-item prop="username">
              <el-input
                v-model="loginForm.username"
                placeholder="用户名"
                :prefix-icon="User"
                maxlength="50"
              />
            </el-form-item>
            <el-form-item prop="password">
              <el-input
                v-model="loginForm.password"
                type="password"
                placeholder="密码"
                :prefix-icon="Lock"
                maxlength="64"
                show-password
              />
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                class="login-submit"
                :loading="loginLoading"
                @click="submitLogin"
              >
                登录
              </el-button>
            </el-form-item>
          </el-form>
        </el-tab-pane>
        <el-tab-pane label="注册" name="register">
          <el-form
            ref="registerFormRef"
            :model="registerForm"
            :rules="registerRules"
            label-width="0"
            @keyup.enter="submitRegister"
          >
            <el-form-item prop="username">
              <el-input
                v-model="registerForm.username"
                placeholder="用户名"
                :prefix-icon="User"
                maxlength="50"
              />
            </el-form-item>
            <el-form-item prop="password">
              <el-input
                v-model="registerForm.password"
                type="password"
                placeholder="密码"
                :prefix-icon="Lock"
                maxlength="64"
                show-password
              />
            </el-form-item>
            <el-form-item prop="confirmPassword">
              <el-input
                v-model="registerForm.confirmPassword"
                type="password"
                placeholder="确认密码"
                :prefix-icon="Lock"
                maxlength="64"
                show-password
              />
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                class="login-submit"
                :loading="registerLoading"
                @click="submitRegister"
              >
                注册
              </el-button>
            </el-form-item>
          </el-form>
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Lock, User } from '@element-plus/icons-vue'
import { login, register } from '../api/auth'
import { setAuth } from '../auth'

const route = useRoute()
const router = useRouter()

const activeTab = ref<'login' | 'register'>('login')

const loginFormRef = ref<FormInstance>()
const loginLoading = ref(false)
const loginForm = reactive({
  username: '',
  password: '',
})

// 校验规则与后端 DTO 一致：username ≤ 50、password ≤ 64
const loginRules: FormRules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { max: 50, message: '用户名长度不能超过50', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { max: 64, message: '密码长度不能超过64', trigger: 'blur' },
  ],
}

const registerFormRef = ref<FormInstance>()
const registerLoading = ref(false)
const registerForm = reactive({
  username: '',
  password: '',
  confirmPassword: '',
})

const registerRules: FormRules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { max: 50, message: '用户名长度不能超过50', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { max: 64, message: '密码长度不能超过64', trigger: 'blur' },
  ],
  confirmPassword: [
    { required: true, message: '请再次输入密码', trigger: 'blur' },
    {
      validator: (_rule, value: string, callback) => {
        if (value !== registerForm.password) {
          callback(new Error('两次输入的密码不一致'))
        } else {
          callback()
        }
      },
      trigger: 'blur',
    },
  ],
}

async function submitLogin() {
  if (loginLoading.value) {
    return
  }
  const valid = await loginFormRef.value?.validate().catch(() => false)
  if (!valid) {
    return
  }
  loginLoading.value = true
  try {
    const result = await login({ username: loginForm.username, password: loginForm.password })
    // 登录成功：写入登录态（JWT + 用户名），返回原目标页面或默认首页
    setAuth(result.token, result.username)
    ElMessage.success('登录成功')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
    await router.push(redirect)
  } catch {
    // 登录失败：拦截器已弹出后端错误提示；保留用户名，密码清空避免残留
    loginForm.password = ''
  } finally {
    loginLoading.value = false
  }
}

async function submitRegister() {
  if (registerLoading.value) {
    return
  }
  const valid = await registerFormRef.value?.validate().catch(() => false)
  if (!valid) {
    return
  }
  registerLoading.value = true
  try {
    await register({ username: registerForm.username, password: registerForm.password })
    // 注册成功：后端不直接发放 Token，引导用户登录
    ElMessage.success('注册成功，请登录')
    loginForm.username = registerForm.username
    loginForm.password = ''
    registerForm.password = ''
    registerForm.confirmPassword = ''
    activeTab.value = 'login'
  } catch {
    // 注册失败：拦截器已弹出后端错误提示（如用户名已存在），保留表单输入便于修改重试
  } finally {
    registerLoading.value = false
  }
}
</script>

<style scoped>
.login-page {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  background: #f5f7fa;
}

.login-card {
  width: 400px;
}

.login-title {
  text-align: center;
  font-size: 18px;
  font-weight: 600;
  color: #303133;
  margin-bottom: 8px;
}

.login-tabs :deep(.el-tabs__item) {
  font-size: 15px;
}

.login-submit {
  width: 100%;
}
</style>
