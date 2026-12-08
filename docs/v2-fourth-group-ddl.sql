-- ============================================================
-- AI 模拟面试与动态评估平台 V2 —— 第四组问题修复 DDL（F11-1 / F11-2）
--
-- 变更内容：
--   A. session_summary.weakness_sources（F11-1）
--      JSON NULL：AI 综合弱项的结构化来源关联 [{"weakness","sourceMessageIds"}]
--      历史报告为 NULL（未记录），新报告即使无有效来源也写入 []（可区分"未记录"与"无来源"）
--   B. answer_score 新字段（F11-2）
--      skill_identity     VARCHAR(255) utf8mb4_0900_bin NULL
--      aggregation_state  VARCHAR(10)  NULL（NULL/PENDING/ASSIGNED/EXCLUDED）
--      weak_point_id      BIGINT       NULL（外键 → weak_point.id）
--   C. weak_point 新字段（F11-2）
--      skill_identity     VARCHAR(255) utf8mb4_0900_bin NULL
--      active_identity    生成列 IF(status='CLOSED', NULL, skill_identity) STORED
--      新唯一索引 uk_user_active_identity(user_id, active_identity)
--   D. answer_score.weak_point_id 外键 fk_score_weak_point + 索引 idx_weak_point
--   E. answer_score CHECK 约束 chk_answer_score_aggregation_state
--   F. 删除旧唯一索引 uk_user_active_skill（先建新索引并验证，后删旧索引）
--
-- 重要约束：
--   * 历史记录新增字段全部保持 NULL，不设任何默认值，不回填、不迁移；
--   * 历史 weak_point 的 skill_identity 保持 NULL，legacy 记录不参与新周期聚合；
--   * 旧索引必须在新索引验证通过后才删除（见第 7 步断言）；
--   * 脚本幂等：每一步先查 information_schema，重复执行无副作用。
--
-- 执行方式（必须显式指定 utf8mb4 客户端字符集）：
--   mysql --default-character-set=utf8mb4 -u<user> -p <db> < docs/v2-fourth-group-ddl.sql
--
-- 注意：MySQL DDL 会隐式提交，不能作为一个整体事务回滚。
--       脚本逐条执行并在关键步骤断言；中途失败时按失败步骤的补偿说明处理，
--       不要盲目重复整个脚本（幂等设计使重跑安全，但需先确认已成功步骤）。
-- ============================================================

SET @schema := DATABASE();

-- ============================================================
-- 0. 断言辅助过程（仅在脚本执行期间存在）
-- ============================================================
DROP PROCEDURE IF EXISTS fourth_group_assert;

DELIMITER $$
CREATE PROCEDURE fourth_group_assert(IN cond INT, IN msg VARCHAR(255))
BEGIN
    IF cond = 0 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = msg;
    END IF;
END$$
DELIMITER ;

-- ============================================================
-- 1. session_summary.weakness_sources（F11-1）
-- ============================================================
SET @col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'session_summary'
      AND COLUMN_NAME = 'weakness_sources'
);
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE session_summary ADD COLUMN weakness_sources JSON NULL COMMENT ''AI 综合弱项的结构化来源关联 [{"weakness","sourceMessageIds"}]；历史报告为 NULL（未记录）'' AFTER coverage_summary',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================================
-- 2. answer_score 新字段（F11-2）
-- ============================================================

-- 2.1 skill_identity
SET @col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
      AND COLUMN_NAME = 'skill_identity'
);
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE answer_score ADD COLUMN skill_identity VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL COMMENT ''归一化技能身份（SkillNameNormalizer.identityOf）；历史记录为 NULL，永不回填'' AFTER skill',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2.2 aggregation_state
SET @col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
      AND COLUMN_NAME = 'aggregation_state'
);
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE answer_score ADD COLUMN aggregation_state VARCHAR(10) NULL COMMENT ''聚合状态：NULL=历史legacy（不参与聚合）/PENDING/ASSIGNED/EXCLUDED；新评分必须显式写入'' AFTER skill_identity',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2.3 weak_point_id
SET @col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
      AND COLUMN_NAME = 'weak_point_id'
);
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE answer_score ADD COLUMN weak_point_id BIGINT NULL COMMENT ''归属的薄弱点周期ID（weak_point.id）；历史记录为 NULL'' AFTER aggregation_state',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================================
-- 3. weak_point.skill_identity（F11-2）
-- ============================================================
SET @col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point'
      AND COLUMN_NAME = 'skill_identity'
);
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE weak_point ADD COLUMN skill_identity VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL COMMENT ''归一化技能身份；历史 legacy 记录为 NULL，永久不参与新周期'' AFTER skill',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================================
-- 4. weak_point.active_identity 生成列（F11-2）
--    CLOSED 记录不参与活跃唯一约束（MySQL 唯一索引允许多个 NULL）
-- ============================================================
SET @col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point'
      AND COLUMN_NAME = 'active_identity'
);
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE weak_point ADD COLUMN active_identity VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin GENERATED ALWAYS AS (IF(status = ''CLOSED'', NULL, skill_identity)) STORED COMMENT ''活跃唯一键（按统一技能身份）；legacy 记录为 NULL''',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================================
-- 5. 新唯一索引 uk_user_active_identity(user_id, active_identity)
-- ============================================================
SET @idx_exists := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point'
      AND INDEX_NAME = 'uk_user_active_identity'
);
SET @ddl := IF(@idx_exists = 0,
    'ALTER TABLE weak_point ADD UNIQUE KEY uk_user_active_identity (user_id, active_identity)',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================================
-- 6. 验证新唯一索引（字段顺序必须为 user_id, active_identity；必须为唯一索引）
--    验证失败即中止脚本，绝不继续删除旧索引
-- ============================================================
CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point'
      AND INDEX_NAME = 'uk_user_active_identity'
      AND NON_UNIQUE = 0
), 'uk_user_active_identity 缺失或不是唯一索引，脚本中止（未删除旧索引）');

CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point'
      AND INDEX_NAME = 'uk_user_active_identity'
      AND SEQ_IN_INDEX = 1 AND COLUMN_NAME = 'user_id'
), 'uk_user_active_identity 第 1 列必须为 user_id，脚本中止（未删除旧索引）');

CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point'
      AND INDEX_NAME = 'uk_user_active_identity'
      AND SEQ_IN_INDEX = 2 AND COLUMN_NAME = 'active_identity'
), 'uk_user_active_identity 第 2 列必须为 active_identity，脚本中止（未删除旧索引）');

-- ============================================================
-- 7. answer_score.weak_point_id 索引 + 外键（F11-2）
-- ============================================================
SET @idx_exists := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
      AND INDEX_NAME = 'idx_weak_point'
);
SET @ddl := IF(@idx_exists = 0,
    'ALTER TABLE answer_score ADD KEY idx_weak_point (weak_point_id)',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @fk_exists := (
    SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
      AND CONSTRAINT_NAME = 'fk_score_weak_point' AND CONSTRAINT_TYPE = 'FOREIGN KEY'
);
SET @ddl := IF(@fk_exists = 0,
    'ALTER TABLE answer_score ADD CONSTRAINT fk_score_weak_point FOREIGN KEY (weak_point_id) REFERENCES weak_point (id) ON DELETE RESTRICT ON UPDATE RESTRICT',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================================
-- 8. answer_score CHECK 约束（F11-2）
--    CASE + ELSE FALSE：非法枚举值返回 FALSE 被拒绝；
--    全部分支使用 IS NULL / IS NOT NULL / LENGTH()，避免三值逻辑 UNKNOWN 被放行。
--    末尾必须写 `END = 1`：MySQL 8.0.46 要求 CHECK 表达式为布尔类型，
--    裸 CASE 返回整数会报 ERROR 3812（已用 _chk_probe 实测验证四态与非法组合）。
-- ============================================================
SET @chk_exists := (
    SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
      AND CONSTRAINT_NAME = 'chk_answer_score_aggregation_state' AND CONSTRAINT_TYPE = 'CHECK'
);
SET @ddl := IF(@chk_exists = 0,
    'ALTER TABLE answer_score ADD CONSTRAINT chk_answer_score_aggregation_state CHECK (CASE WHEN aggregation_state IS NULL THEN (skill_identity IS NULL AND weak_point_id IS NULL) WHEN aggregation_state = ''PENDING'' THEN (skill_identity IS NOT NULL AND LENGTH(skill_identity) > 0 AND weak_point_id IS NULL) WHEN aggregation_state = ''ASSIGNED'' THEN (skill_identity IS NOT NULL AND LENGTH(skill_identity) > 0 AND weak_point_id IS NOT NULL) WHEN aggregation_state = ''EXCLUDED'' THEN (weak_point_id IS NULL AND (skill_identity IS NULL OR LENGTH(skill_identity) > 0)) ELSE FALSE END = 1)',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================================
-- 9. 验证新增对象（字段类型/字符集/排序规则/生成列表达式/外键/CHECK）
-- ============================================================
CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score' AND COLUMN_NAME = 'skill_identity'
      AND DATA_TYPE = 'varchar' AND CHARACTER_MAXIMUM_LENGTH = 255
      AND CHARACTER_SET_NAME = 'utf8mb4' AND COLLATION_NAME = 'utf8mb4_0900_bin'
      AND IS_NULLABLE = 'YES'
), 'answer_score.skill_identity 类型/字符集/排序规则/可空性不符合设计');

CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point' AND COLUMN_NAME = 'skill_identity'
      AND DATA_TYPE = 'varchar' AND CHARACTER_MAXIMUM_LENGTH = 255
      AND CHARACTER_SET_NAME = 'utf8mb4' AND COLLATION_NAME = 'utf8mb4_0900_bin'
      AND IS_NULLABLE = 'YES'
), 'weak_point.skill_identity 类型/字符集/排序规则/可空性不符合设计');

CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point' AND COLUMN_NAME = 'active_identity'
      AND EXTRA LIKE '%STORED GENERATED%'
      AND GENERATION_EXPRESSION LIKE '%CLOSED%'
      AND GENERATION_EXPRESSION LIKE '%skill_identity%'
), 'weak_point.active_identity 生成列缺失或表达式不符合设计');

CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
      AND CONSTRAINT_NAME = 'fk_score_weak_point' AND CONSTRAINT_TYPE = 'FOREIGN KEY'
), 'fk_score_weak_point 外键缺失');

CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.REFERENTIAL_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA COLLATE utf8mb3_general_ci = @schema
      AND CONSTRAINT_NAME COLLATE utf8mb3_general_ci = 'fk_score_weak_point'
      -- MySQL 8.0.46 的 REFERENTIAL_CONSTRAINTS 相关列使用 utf8mb3_tolower_ci，
      -- 与字面量默认排序规则比较会报 ERROR 1267，必须显式统一排序规则
      AND REFERENCED_TABLE_NAME COLLATE utf8mb3_general_ci = 'weak_point'
      AND DELETE_RULE COLLATE utf8mb3_general_ci = 'RESTRICT'
      AND UPDATE_RULE COLLATE utf8mb3_general_ci = 'RESTRICT'
), 'fk_score_weak_point 外键引用或删除/更新规则不符合设计');

CALL fourth_group_assert((
    SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
      AND CONSTRAINT_NAME = 'chk_answer_score_aggregation_state' AND CONSTRAINT_TYPE = 'CHECK'
), 'chk_answer_score_aggregation_state CHECK 约束缺失');

-- ============================================================
-- 10. 删除旧唯一索引 uk_user_active_skill（新索引已验证通过）
-- ============================================================
SET @old_idx_exists := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'weak_point'
      AND INDEX_NAME = 'uk_user_active_skill'
);
SET @ddl := IF(@old_idx_exists > 0,
    'ALTER TABLE weak_point DROP INDEX uk_user_active_skill',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================================
-- 11. 最终结构检查（输出实际结构，供人工核对与验收留证）
-- ============================================================
SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, CHARACTER_SET_NAME, COLLATION_NAME,
       IS_NULLABLE, EXTRA, GENERATION_EXPRESSION
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = @schema
  AND TABLE_NAME IN ('answer_score', 'weak_point', 'session_summary')
  AND COLUMN_NAME IN ('skill_identity', 'aggregation_state', 'weak_point_id',
                      'active_identity', 'weakness_sources')
ORDER BY TABLE_NAME, ORDINAL_POSITION;

SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = @schema
  AND TABLE_NAME IN ('answer_score', 'weak_point')
  AND INDEX_NAME IN ('uk_user_active_identity', 'uk_user_active_skill', 'idx_weak_point')
ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX;

SELECT CONSTRAINT_NAME, CONSTRAINT_TYPE
FROM information_schema.TABLE_CONSTRAINTS
WHERE TABLE_SCHEMA = @schema AND TABLE_NAME = 'answer_score'
  AND CONSTRAINT_TYPE IN ('FOREIGN KEY', 'CHECK')
ORDER BY CONSTRAINT_NAME;

-- 清理辅助过程
DROP PROCEDURE IF EXISTS fourth_group_assert;
