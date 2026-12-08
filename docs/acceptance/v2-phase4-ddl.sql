-- ============================================================
-- Phase 4 DDL：AI 调用日志
-- 数据库：ai_interview_demo_accept（MySQL 8.0）
-- 执行时间：2026-10-15（Phase 4 Task 1）
--
-- 设计要点：
-- 1. 追加型日志表：无 update_time / deleted（只插入不更新、不逻辑删除）。
-- 2. 独立事务落库（REQUIRES_NEW）：业务事务回滚不影响日志保留；
--    日志写入失败由服务端告警兜底，不反向破坏业务成功结果。
-- 3. Token 未知值存 NULL（不以 0 冒充）；Mock 等无 usage 场景为 NULL。
-- 4. 不保存 Prompt / 模型输出 / 简历 / JD / 面试回答等业务原文；
--    error_message 为整理后的失败消息，列宽 500 + 服务端截断双重保障。
-- 5. business_type / business_id 关联业务对象（无外键，允许 NULL）：
--    JD 解析        → JD_VERSION + job_description_version.id
--    简历解析       → RESUME + resume.id
--    面试出题       → INTERVIEW_SESSION + interview_session.id
--    回答分析       → INTERVIEW_SESSION + interview_session.id
--    综合评分       → INTERVIEW_SESSION + interview_session.id
--    练习生成       → WEAK_POINT + weak_point.id
--    无明确业务对象的调用（如未来的独立调试调用）允许两列均为 NULL。
-- 6. 幂等：仅 CREATE TABLE IF NOT EXISTS，不修改任何现有表；
--    重复执行无副作用，不引入迁移框架，不含任何连接凭据。
-- ============================================================

USE ai_interview_demo_accept;

CREATE TABLE IF NOT EXISTS ai_call_log (
    id                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id           BIGINT       NOT NULL COMMENT '所属用户ID（触发调用的登录用户）',
    scene             VARCHAR(30)  NOT NULL COMMENT 'AI调用场景：JD_ANALYSIS/RESUME_ANALYSIS/QUESTION_GENERATION/ANSWER_ANALYSIS/EVALUATION/PRACTICE_GENERATION',
    provider          VARCHAR(20)  NOT NULL COMMENT 'Provider：deepseek/ollama/mock',
    model             VARCHAR(50)  NULL COMMENT '实际模型名称（Mock 等无法获取时为 NULL）',
    status            TINYINT      NOT NULL COMMENT '调用状态：1成功 2失败',
    business_type     VARCHAR(30)  NULL COMMENT '关联业务对象类型：JD_VERSION/RESUME/INTERVIEW_SESSION/WEAK_POINT（无明确对象时为 NULL）',
    business_id       BIGINT       NULL COMMENT '关联业务对象ID（business_type 为 NULL 时同为 NULL）',
    error_type        VARCHAR(30)  NULL COMMENT '失败分类（成功时为 NULL）',
    error_message     VARCHAR(500) NULL COMMENT '失败信息（服务端截断至 500 字符）',
    prompt_tokens     INT          NULL COMMENT '输入Token（未知为 NULL）',
    completion_tokens INT          NULL COMMENT '输出Token（未知为 NULL）',
    total_tokens      INT          NULL COMMENT '总Token（未知为 NULL）',
    start_time        DATETIME     NOT NULL COMMENT '调用开始时间',
    end_time          DATETIME     NOT NULL COMMENT '调用结束时间（含异常路径）',
    create_time       DATETIME     NOT NULL COMMENT '记录创建时间',
    PRIMARY KEY (id),
    KEY idx_user_create (user_id, create_time),
    KEY idx_scene_create (scene, create_time),
    KEY idx_business (business_type, business_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'AI调用日志表';

-- ============================================================
-- Phase 4 Task 4-2 DDL：JD 解析任务状态管理
-- 执行时间：2026-10-15（Phase 4 Task 4-2）
--
-- 变更内容：job_description_version 增加 error_message 列。
--   仅保存固定安全摘要（如 "AI 服务连接超时，请稍后重试"），
--   不保存异常原文；技术细节记录于 ai_call_log 与服务端日志。
-- 幂等：通过 information_schema 预检，仅当列不存在时执行 ALTER；
--   重复执行无副作用，不引入迁移框架，不含任何连接凭据。
--   列位置不影响 MyBatis 按列名映射。
-- ============================================================

USE ai_interview_demo_accept;

SET @col_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ai_interview_demo_accept'
      AND TABLE_NAME = 'job_description_version'
      AND COLUMN_NAME = 'error_message'
);

SET @ddl := IF(
    @col_exists = 0,
    'ALTER TABLE job_description_version ADD COLUMN error_message VARCHAR(500) NULL COMMENT ''AI解析失败原因（固定安全摘要，不含异常原文）''',
    'SELECT ''job_description_version.error_message 已存在，跳过'''
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ============================================================
-- Phase 4 Task 4-3 DDL：简历解析任务状态管理
-- 执行时间：2026-10-15（Phase 4 Task 4-3）
-- 执行状态：已执行（两列已添加并完成历史数据回填；重复执行幂等无副作用）
--
-- 变更内容：resume 增加 status、error_message 两列。
--   status：解析任务状态 0待解析 1解析中 2解析完成 3解析失败
--           （NOT NULL DEFAULT 0，与 job_description_version.status 语义一致）。
--   error_message：仅保存固定安全摘要（如 "AI 服务连接超时，请稍后重试"），
--   不保存异常原文；技术细节记录于 ai_call_log 与服务端日志。
-- 历史数据回填：已存在成功分析记录（resume_analysis.status=1）的简历
--   由 0 回填为 2；仅更新 status=0 的行，不覆盖其他状态；
--   不修改、不删除任何 resume_analysis 历史记录。
-- 幂等：两列均通过 information_schema 预检，仅当列不存在时执行 ALTER；
--   回填以 status=0 为条件，重复执行无副作用；
--   不引入迁移框架，不含任何连接凭据。
-- ============================================================

USE ai_interview_demo_accept;

SET @resume_status_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ai_interview_demo_accept'
      AND TABLE_NAME = 'resume'
      AND COLUMN_NAME = 'status'
);

SET @ddl := IF(
    @resume_status_exists = 0,
    'ALTER TABLE resume ADD COLUMN status TINYINT NOT NULL DEFAULT 0 COMMENT ''简历解析状态：0待解析 1解析中 2解析完成 3解析失败''',
    'SELECT ''resume.status 已存在，跳过'''
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @resume_errmsg_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ai_interview_demo_accept'
      AND TABLE_NAME = 'resume'
      AND COLUMN_NAME = 'error_message'
);

SET @ddl := IF(
    @resume_errmsg_exists = 0,
    'ALTER TABLE resume ADD COLUMN error_message VARCHAR(500) NULL COMMENT ''AI解析失败原因（固定安全摘要，不含异常原文）''',
    'SELECT ''resume.error_message 已存在，跳过'''
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 历史数据回填：已存在成功分析记录的简历 0 → 2。
-- 回填前重新预检（首次执行时列刚由本脚本新增，预检结果必然为 1）；
-- 条件 status = 0 保证不覆盖其他状态、重复执行无副作用。
SET @resume_status_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ai_interview_demo_accept'
      AND TABLE_NAME = 'resume'
      AND COLUMN_NAME = 'status'
);

SET @backfill := IF(
    @resume_status_exists = 1,
    'UPDATE resume SET status = 2 WHERE status = 0 AND EXISTS (SELECT 1 FROM resume_analysis ra WHERE ra.resume_id = resume.id AND ra.status = 1)',
    'SELECT ''resume.status 不存在，跳过历史数据回填'''
);

PREPARE stmt FROM @backfill;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ============================================================
-- Phase 4 Task 4-4 DDL：报告生成任务状态管理
-- 执行时间：2026-10-16（Phase 4 Task 4-4）
-- 执行状态：已执行（两列已添加并完成历史数据回填，回填恰 1 行；重复执行幂等无副作用）
--
-- 变更内容：interview_session 增加 report_status、report_error_message 两列。
--   report_status：报告生成状态 0未生成 1生成中 2已生成 3生成失败
--           （NOT NULL DEFAULT 0；与会话面试流程状态 status 相互独立，
--           每场面试至多一份报告，不支持重新生成）。
--   report_error_message：仅保存固定安全摘要（如 "报告生成失败，请稍后重试"），
--   不保存异常原文；技术细节记录于 ai_call_log 与服务端日志。
-- 历史数据回填：已存在报告记录（session_summary）的会话由 0 回填为 2；
--   仅更新 report_status = 0 的行，不覆盖其他状态；
--   不修改、不删除任何 session_summary / answer_score / weak_point 历史记录。
-- 幂等：两列均通过 information_schema 预检，仅当列不存在时执行 ALTER；
--   回填以 report_status = 0 为条件，重复执行无副作用；
--   不引入迁移框架，不含任何连接凭据。
-- ============================================================

USE ai_interview_demo_accept;

SET @report_status_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ai_interview_demo_accept'
      AND TABLE_NAME = 'interview_session'
      AND COLUMN_NAME = 'report_status'
);

SET @ddl := IF(
    @report_status_exists = 0,
    'ALTER TABLE interview_session ADD COLUMN report_status TINYINT NOT NULL DEFAULT 0 COMMENT ''报告生成状态：0未生成 1生成中 2已生成 3生成失败''',
    'SELECT ''interview_session.report_status 已存在，跳过'''
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @report_errmsg_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ai_interview_demo_accept'
      AND TABLE_NAME = 'interview_session'
      AND COLUMN_NAME = 'report_error_message'
);

SET @ddl := IF(
    @report_errmsg_exists = 0,
    'ALTER TABLE interview_session ADD COLUMN report_error_message VARCHAR(500) NULL COMMENT ''报告生成失败原因（固定安全摘要，不含异常原文）''',
    'SELECT ''interview_session.report_error_message 已存在，跳过'''
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 历史数据回填：已存在报告记录的会话 0 → 2。
-- 回填前重新预检（首次执行时列刚由本脚本新增，预检结果必然为 1）；
-- 条件 report_status = 0 保证不覆盖其他状态、重复执行无副作用。
SET @report_status_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ai_interview_demo_accept'
      AND TABLE_NAME = 'interview_session'
      AND COLUMN_NAME = 'report_status'
);

SET @backfill := IF(
    @report_status_exists = 1,
    'UPDATE interview_session SET report_status = 2 WHERE report_status = 0 AND EXISTS (SELECT 1 FROM session_summary ss WHERE ss.session_id = interview_session.id)',
    'SELECT ''interview_session.report_status 不存在，跳过历史数据回填'''
);

PREPARE stmt FROM @backfill;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
