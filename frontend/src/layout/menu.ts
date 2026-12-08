import type { Component } from 'vue'
import {
  ChatDotRound,
  Clock,
  DataAnalysis,
  Document,
  EditPen,
  HomeFilled,
  Suitcase,
  Warning,
} from '@element-plus/icons-vue'
import HomeView from '../views/HomeView.vue'
import JobDescriptionView from '../views/JobDescriptionView.vue'
import ResumeView from '../views/ResumeView.vue'
import InterviewView from '../views/InterviewView.vue'
import ReportView from '../views/ReportView.vue'
import WeakPointView from '../views/WeakPointView.vue'
import PracticeView from '../views/PracticeView.vue'
import HistoryView from '../views/HistoryView.vue'

/**
 * 左侧导航配置：路由、菜单与页面组件的唯一来源。
 */
export interface NavItem {
  /** 完整路由路径（同时作为菜单 index，保证高亮与路由一致） */
  path: string
  name: string
  title: string
  icon: Component
  component: Component
}

export const navItems: NavItem[] = [
  { path: '/', name: 'home', title: '首页', icon: HomeFilled, component: HomeView },
  { path: '/job-descriptions', name: 'job-descriptions', title: '岗位管理', icon: Suitcase, component: JobDescriptionView },
  { path: '/resumes', name: 'resumes', title: '简历管理', icon: Document, component: ResumeView },
  { path: '/interviews', name: 'interviews', title: '模拟面试', icon: ChatDotRound, component: InterviewView },
  { path: '/reports', name: 'reports', title: '面试报告', icon: DataAnalysis, component: ReportView },
  { path: '/weak-points', name: 'weak-points', title: '薄弱点管理', icon: Warning, component: WeakPointView },
  { path: '/practice', name: 'practice', title: '针对性练习', icon: EditPen, component: PracticeView },
  { path: '/history', name: 'history', title: '历史面试', icon: Clock, component: HistoryView },
]
