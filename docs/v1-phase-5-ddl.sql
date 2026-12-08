-- ============================================================
-- 阶段 5 DDL：能力评估、报告、薄弱点与练习
-- 数据库：ai_interview（MySQL 8.0）
-- 执行时间：2026-10-09（阶段 5 开发）
--
-- 设计要点：
-- 1. answer_score 按 (session_id, message_id) 唯一，message_id 指向 ANALYSIS 消息；
--    冗余 user_id，便于"用户 × 技能"跨场历史聚合。
-- 2. session_summary 按 session_id 唯一，保证报告幂等（重复请求直接返回已有报告）。
-- 3. weak_point 通过生成列 active_key 实现"同一用户同一技能最多一条非 CLOSED 记录"
--    （MySQL 唯一索引允许多个 NULL，CLOSED 记录可保留多条历史）。
-- 4. practice_question 按 (weak_point_id, question_type) 唯一，防止重复生成。
-- 5. JSON 列沿用项目惯例，实体层以 String 映射（analysis_result / structured_data 同款）。
-- ============================================================

-- 1) 单题评分表：每条对应一个有效回答及其 ANALYSIS 证据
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT ='单题评分表';

-- 2) 会话评估报告表：每场面试最多一份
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT ='会话评估报告表';

-- 3) 薄弱点表：同一用户同一技能最多一条活跃（非CLOSED）记录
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT ='薄弱点表';

-- 4) 练习题表：每个薄弱点每类题型最多一条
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT ='练习题表';
