-- ============================================================
-- 阶段 7 任务 1：完整数据库初始化脚本（可复现）
-- 数据库：ai_interview_demo_accept（MySQL 8.0，实际版本 8.0.46）
-- 覆盖：全部 13 张表（与真实数据库结构逐项核对一致，2026-10-10 内省）
--
-- 结构依据（以真实数据库为唯一事实来源）：
-- 1. 实际数据库 ai_interview_demo_accept 的真实表结构（2026-10-10 由 IDE 数据源内省获得，
--    字段 / 类型 / 默认值 / 主键 / 索引 / 唯一约束 / 注释 / 字符集 / 生成列均逐项核对）；
-- 2. docs/v1-phase-5-ddl.sql（阶段 5 四张表的原始建表 DDL，与真实库核对一致，
--    本脚本保留其历史用途，不做修改）。
--
-- 约定：
-- 1. 无显式外键，表间为业务逻辑关联（与真实库一致，本脚本不擅自新增外键）。
-- 2. 幂等脚本：仅 CREATE DATABASE / TABLE IF NOT EXISTS，不 DROP、不含种子数据；
--    重复执行不会破坏已有数据。AUTO_INCREMENT 现值属运行态数据，不予固化。
-- 3. 数据库默认排序规则 utf8mb4_general_ci（与真实库一致）；
--    业务表显式声明 utf8mb4_0900_ai_ci；test_user 沿用库默认 utf8mb4_general_ci（真实现状）。
-- 4. test_user 为阶段 1 遗留测试脚手架表（TestUser / Hello 系列），真实库中存在，予以保留。
-- ============================================================

CREATE DATABASE IF NOT EXISTS ai_interview_demo_accept
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_general_ci;

USE ai_interview_demo_accept;

-- ============================================================
-- 1. 用户表
-- ============================================================
CREATE TABLE IF NOT EXISTS users (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    username    VARCHAR(50)  NOT NULL COMMENT '用户名',
    email       VARCHAR(100) NULL COMMENT '邮箱',
    password    VARCHAR(100) NULL COMMENT 'BCrypt密码哈希（V2 Phase 1 新增，V1 遗留用户为 NULL）',
    deleted     TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除标志：0未删除 1已删除',
    create_time DATETIME     NOT NULL COMMENT '创建时间',
    update_time DATETIME     NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_users_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户表';

-- ============================================================
-- 2. JD 相关表
-- ============================================================

-- 2.1) JD 岗位主表（标题与内容在版本表中，主表仅存归属与逻辑删除）
CREATE TABLE IF NOT EXISTS job_description (
    id          BIGINT   NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id     BIGINT   NOT NULL COMMENT '所属用户ID',
    deleted     TINYINT  NOT NULL DEFAULT 0 COMMENT '逻辑删除标志：0未删除 1已删除',
    create_time DATETIME NOT NULL COMMENT '创建时间',
    update_time DATETIME NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_user_id (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'JD岗位表';

-- 2.2) JD 版本表：同一 JD 的 (job_description_id, version) 唯一
CREATE TABLE IF NOT EXISTS job_description_version (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    job_description_id BIGINT       NOT NULL COMMENT '所属JD岗位ID',
    version            INT          NOT NULL COMMENT '版本号，后端自动生成',
    title              VARCHAR(100) NOT NULL COMMENT 'JD版本标题',
    content            TEXT         NOT NULL COMMENT 'JD版本内容',
    status             TINYINT      NOT NULL DEFAULT 0 COMMENT 'AI分析状态：0待解析 1解析中 2解析完成 3解析失败',
    create_time        DATETIME     NOT NULL COMMENT '创建时间',
    update_time        DATETIME     NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_job_version (job_description_id, version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'JD版本表';

-- 2.3) JD 版本 AI 分析记录表（每次分析一条）
CREATE TABLE IF NOT EXISTS job_description_analysis (
    id                        BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    job_description_version_id BIGINT     NOT NULL COMMENT '所属JD版本ID',
    status                    TINYINT     NOT NULL DEFAULT 0 COMMENT '分析状态：0分析中 1分析成功 2分析失败',
    analysis_result           JSON        NULL COMMENT '分析结果（结构化JSON）',
    model_name                VARCHAR(50) NOT NULL COMMENT '本次分析使用的模型名称',
    create_time               DATETIME    NOT NULL COMMENT '创建时间',
    update_time               DATETIME    NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_version_id (job_description_version_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'JD版本AI分析记录表';

-- ============================================================
-- 3. 简历相关表
-- ============================================================

-- 3.1) 简历表（文本简历，content 存原始文本）
CREATE TABLE IF NOT EXISTS resume (
    id          BIGINT   NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id     BIGINT   NOT NULL COMMENT '所属用户ID',
    content     TEXT     NOT NULL COMMENT '简历原始文本',
    deleted     TINYINT  NOT NULL DEFAULT 0 COMMENT '逻辑删除标志：0未删除 1已删除',
    create_time DATETIME NOT NULL COMMENT '创建时间',
    update_time DATETIME NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_user_id (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '简历表';

-- 3.2) 简历 AI 分析记录表（每次分析一条）
CREATE TABLE IF NOT EXISTS resume_analysis (
    id              BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    resume_id       BIGINT      NOT NULL COMMENT '所属简历ID',
    status          TINYINT     NOT NULL DEFAULT 0 COMMENT '分析状态：0分析中 1分析成功 2分析失败',
    analysis_result JSON        NULL COMMENT '分析结果（结构化JSON）',
    model_name      VARCHAR(50) NOT NULL COMMENT '本次分析使用的模型名称',
    create_time     DATETIME    NOT NULL COMMENT '创建时间',
    update_time     DATETIME    NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_resume_id (resume_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '简历AI分析记录表';

-- ============================================================
-- 4. 面试相关表
-- ============================================================

-- 4.1) 面试会话表（绑定 JD 版本 + 简历，含状态机与评分）
CREATE TABLE IF NOT EXISTS interview_session (
    id                        BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id                   BIGINT        NOT NULL COMMENT '所属用户ID',
    job_description_version_id BIGINT       NULL COMMENT '绑定的JD版本ID',
    resume_id                 BIGINT        NULL COMMENT '绑定的简历ID',
    status                    VARCHAR(20)   NOT NULL DEFAULT 'INIT' COMMENT '面试状态：INIT/WAIT_ANSWER/FOLLOW_UP/SWITCH/END',
    current_skill             VARCHAR(100)  NULL COMMENT '当前考察技能',
    score                     DECIMAL(5, 2) NULL COMMENT '面试评分（未完成评分为NULL）',
    create_time               DATETIME      NOT NULL COMMENT '创建时间',
    update_time               DATETIME      NOT NULL COMMENT '更新时间',
    end_time                  DATETIME      NULL COMMENT '结束时间',
    PRIMARY KEY (id),
    KEY idx_user_id (user_id),
    KEY idx_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '面试会话表';

-- 4.2) 面试消息表（QUESTION / ANSWER / ANALYSIS 三类消息）
CREATE TABLE IF NOT EXISTS interview_message (
    id              BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    session_id      BIGINT      NOT NULL COMMENT '所属面试会话ID',
    role            VARCHAR(20) NOT NULL COMMENT '消息角色：AI / USER',
    message_type    VARCHAR(20) NOT NULL DEFAULT 'QUESTION' COMMENT '消息类型：QUESTION问题/ANSWER回答/ANALYSIS分析',
    skill           VARCHAR(100) NULL COMMENT '关联技能',
    level           VARCHAR(20)  NULL COMMENT '能力层级L1-L5',
    content         TEXT        NOT NULL COMMENT '消息内容',
    structured_data JSON        NULL COMMENT '结构化附加数据（问题元信息或回答分析结果）',
    create_time     DATETIME    NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_session_id (session_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '面试消息表';

-- ============================================================
-- 5. 能力评估、报告、薄弱点与练习（阶段 5，与 docs/v1-phase-5-ddl.sql 一致）
-- ============================================================

-- 5.1) 单题评分表：每条对应一个有效回答及其 ANALYSIS 证据
CREATE TABLE IF NOT EXISTS answer_score (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    session_id       BIGINT       NOT NULL COMMENT '所属面试会话ID',
    user_id          BIGINT       NOT NULL COMMENT '所属用户ID（冗余自会话，便于按用户×技能聚合）',
    message_id       BIGINT       NOT NULL COMMENT '对应 ANALYSIS 消息ID（同一题的 QUESTION/ANSWER/ANALYSIS 链已验证）',
    skill            VARCHAR(100) NOT NULL COMMENT '考察技能',
    capability_level VARCHAR(10)  NOT NULL COMMENT '能力层级L1-L5',
    score            DECIMAL(3,1) NOT NULL COMMENT '单题得分1-10',
    confidence       DECIMAL(4,3) NOT NULL COMMENT '置信度0-1',
    reasoning        TEXT         NOT NULL COMMENT '评分理由',
    strengths        JSON         NULL COMMENT '回答亮点数组',
    weaknesses       JSON         NULL COMMENT '回答不足数组',
    evidence         JSON         NULL COMMENT '证据点数组',
    create_time      DATETIME     NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_session_message (session_id, message_id),
    KEY idx_user_skill (user_id, skill),
    KEY idx_session_id (session_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '单题评分表';

-- 5.2) 会话评估报告表：每场面试最多一份
CREATE TABLE IF NOT EXISTS session_summary (
    id                          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    session_id                  BIGINT       NOT NULL COMMENT '所属面试会话ID',
    user_id                     BIGINT       NOT NULL COMMENT '所属用户ID',
    total_score                 DECIMAL(5,2) NOT NULL COMMENT '总分（后端按权重公式计算）',
    technical_depth_score       DECIMAL(3,1) NOT NULL COMMENT '技术深度 1-10（权重30%）',
    problem_solving_score       DECIMAL(3,1) NOT NULL COMMENT '问题解决能力 1-10（权重25%）',
    project_authenticity_score  DECIMAL(3,1) NOT NULL COMMENT '项目真实性 1-10（权重20%）',
    communication_score         DECIMAL(3,1) NOT NULL COMMENT '沟通表达 1-10（权重10%）',
    jd_fit_score                DECIMAL(3,1) NOT NULL COMMENT 'JD匹配度 1-10（权重15%）',
    dimension_explanations      JSON         NULL COMMENT '五维度解释 {technicalDepth: "...", problemSolving: ...}',
    skill_performance           JSON         NOT NULL COMMENT '技能表现 [{"skill","score","comment"}]（skill.score 为后端聚合，可复算）',
    jd_match                    JSON         NOT NULL COMMENT 'JD匹配情况 {"score","comment"}',
    overall_comment             TEXT         NOT NULL COMMENT '总体评价',
    strengths                   JSON         NOT NULL COMMENT '主要优势数组',
    weaknesses                  JSON         NOT NULL COMMENT '主要不足数组',
    suggestions                 JSON         NOT NULL COMMENT '改进建议数组',
    evidence_refs               JSON         NULL COMMENT '报告引用的 ANALYSIS 消息ID数组（证据追溯）',
    create_time                 DATETIME     NOT NULL COMMENT '创建时间',
    update_time                 DATETIME     NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_session_id (session_id),
    KEY idx_user_id (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '会话评估报告表';

-- 5.3) 薄弱点表：同一用户同一技能最多一条活跃（非CLOSED）记录
CREATE TABLE IF NOT EXISTS weak_point (
    id                     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id                BIGINT       NOT NULL COMMENT '所属用户ID',
    skill                  VARCHAR(100) NOT NULL COMMENT '技能名称',
    weakness_type          VARCHAR(30)  NOT NULL COMMENT '薄弱点类型：CONCEPT/DEPTH/PROJECT_PRACTICE/COMMUNICATION',
    description            VARCHAR(500) NULL COMMENT '薄弱点描述',
    evidence_summary       TEXT         NULL COMMENT '证据摘要（来自低分评分的 weaknesses/证据）',
    status                 VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE/IMPROVING/CLOSED',
    low_score_count        INT          NOT NULL DEFAULT 0 COMMENT '累计低分次数（score<6）',
    high_score_count       INT          NOT NULL DEFAULT 0 COMMENT '累计改善次数（score>7）',
    consecutive_pass_count INT          NOT NULL DEFAULT 0 COMMENT '连续通过次数（score>=7，未通过即清零）',
    last_score_id          BIGINT       NULL COMMENT '最近关联评分ID（answer_score.id）',
    last_score_value       DECIMAL(3,1) NULL COMMENT '最近关联评分值',
    create_time            DATETIME     NOT NULL COMMENT '创建时间',
    update_time            DATETIME     NOT NULL COMMENT '更新时间',
    close_time             DATETIME     NULL COMMENT '关闭时间（CLOSED后再次低分可开新周期）',
    -- 生成列：CLOSED 记录不参与活跃唯一约束（MySQL 唯一索引允许多个 NULL）
    active_key             VARCHAR(100) GENERATED ALWAYS AS (IF(status = 'CLOSED', NULL, skill)) STORED COMMENT '活跃唯一键',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_active_skill (user_id, active_key),
    KEY idx_user_id (user_id),
    KEY idx_skill (skill)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '薄弱点表';

-- 5.4) 练习题表：每个薄弱点每类题型最多一条
CREATE TABLE IF NOT EXISTS practice_question (
    id                     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    weak_point_id          BIGINT       NOT NULL COMMENT '所属薄弱点ID',
    user_id                BIGINT       NOT NULL COMMENT '所属用户ID（冗余自薄弱点）',
    question_type          VARCHAR(20)  NOT NULL COMMENT '题型：CONCEPT/PRINCIPLE/SCENARIO',
    title                  VARCHAR(200) NOT NULL COMMENT '题目标题',
    question_content       TEXT         NOT NULL COMMENT '题目内容',
    training_goal          VARCHAR(500) NULL COMMENT '训练目标',
    reference_answer_points JSON        NULL COMMENT '参考答案要点数组',
    create_time            DATETIME     NOT NULL COMMENT '创建时间',
    update_time            DATETIME     NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_weak_point_type (weak_point_id, question_type),
    KEY idx_weak_point_id (weak_point_id),
    KEY idx_user_id (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '练习题表';

-- ============================================================
-- 6. 遗留测试表（阶段 1 测试脚手架：TestUser / Hello 系列）
--    真实库中存在，予以保留；无表注释、无列注释、沿用库默认排序规则（真实现状）。
-- ============================================================
CREATE TABLE IF NOT EXISTS test_user (
    id   BIGINT      NOT NULL AUTO_INCREMENT,
    name VARCHAR(50) NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci;
