-- ============================================================
-- AI 模拟面试与动态评估平台 V2 —— 第一组问题修复 DDL（阶段 E）
--
-- 变更内容（只增列 / 只改注释，不删不改数据类型）：
--   1. session_summary 新增 coverage_summary：技能覆盖摘要（JSON）
--      —— 与面试结束判定共用 CoverageAnalyzer 口径（有效三元组 + 只统计 JD 中的 high 技能）
--   2. ai_call_log.scene 注释补充 QUESTION_CONSISTENCY（阶段 D 新增的一致性判定场景）
--      列类型仍为 VARCHAR(30)，'QUESTION_CONSISTENCY' 长度 20，无需扩宽
--
-- 幂等：列存在性通过 information_schema 预检，重复执行无副作用；
--       注释更新为等值 MODIFY，天然幂等。
-- 安全：不引入迁移框架、不含任何连接凭据、不使用 DATABASE() 之外的环境信息。
--       脚本使用当前库（DATABASE()），因此开发库与独立测试库均可直接执行。
--
-- 执行方式（必须显式指定 utf8mb4 客户端字符集）：
--   mysql --default-character-set=utf8mb4 -u<user> -p <db> < docs/v2-first-group-ddl.sql
--   本文件为 UTF-8 编码；若客户端字符集为 GBK/cp936（Windows 控制台默认），
--   中文列注释会被写成乱码（列类型与可空性不受影响）。已发生过一次该问题，
--   重跑本脚本（带上述参数）即可覆盖为正确注释。
-- 回滚（如需）：
--   ALTER TABLE session_summary DROP COLUMN coverage_summary;
--   （仅回滚列；历史报告该列为 NULL，前端显示"历史报告未记录"）
-- ============================================================

-- 1) session_summary.coverage_summary
SET @schema := DATABASE();

SET @col_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema
      AND TABLE_NAME = 'session_summary'
      AND COLUMN_NAME = 'coverage_summary'
);

SET @ddl := IF(
    @col_exists = 0,
    'ALTER TABLE session_summary ADD COLUMN coverage_summary JSON NULL COMMENT ''技能覆盖摘要 {"requiredHighSkills","coveredHighSkills","uncoveredHighSkills","coveredSkills","validAnswerCount","complete"}；历史报告为 NULL（未记录）'' AFTER evidence_refs',
    'SELECT 1'
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2) ai_call_log.scene 注释同步（新增 QUESTION_CONSISTENCY 场景）
SET @log_exists := (
    SELECT COUNT(*)
    FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = @schema
      AND TABLE_NAME = 'ai_call_log'
);

SET @ddl := IF(
    @log_exists = 1,
    'ALTER TABLE ai_call_log MODIFY COLUMN scene VARCHAR(30) NOT NULL COMMENT ''AI调用场景：JD_ANALYSIS/RESUME_ANALYSIS/QUESTION_GENERATION/QUESTION_CONSISTENCY/ANSWER_ANALYSIS/EVALUATION/PRACTICE_GENERATION''',
    'SELECT 1'
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
