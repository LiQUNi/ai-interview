package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 单题评分实体：每条对应一个有效回答及其 ANALYSIS 证据。
 * message_id 指向对应 ANALYSIS 消息，(session_id, message_id) 唯一。
 */
@Data
@TableName("answer_score")
public class AnswerScore {

    /**
     * 聚合状态：历史 legacy 记录（本列上线前生成）永久为 NULL，不参与新周期聚合。
     * （NULL 没有对应常量：代码中一律用 {@code aggregationState == null} 表达"历史记录"。）
     */
    public static final String AGGREGATION_PENDING = "PENDING";

    /**
     * 已归属某个具体 weak_point 周期（单向，不可回退、不可转移）。
     */
    public static final String AGGREGATION_ASSIGNED = "ASSIGNED";

    /**
     * 身份无法规范化或超长：不参与任何后续聚合，永久不能重新纳入。
     */
    public static final String AGGREGATION_EXCLUDED = "EXCLUDED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;

    /**
     * 冗余自会话，便于按用户 × 技能聚合跨场历史
     */
    private Long userId;

    /**
     * 对应 ANALYSIS 消息ID
     */
    private Long messageId;

    private String skill;

    /**
     * 归一化技能身份（SkillNameNormalizer.identityOf，含显式别名映射）。
     * 历史 legacy 记录为 NULL，永不回填；新评分在统一写入边界计算。
     */
    private String skillIdentity;

    /**
     * 聚合状态：NULL（历史 legacy）/ PENDING / ASSIGNED / EXCLUDED。
     * 新评分必须显式写入，不得依赖默认值。
     */
    private String aggregationState;

    /**
     * 归属的薄弱点周期ID（weak_point.id）；仅 ASSIGNED 非空。
     */
    private Long weakPointId;

    /**
     * 能力层级 L1-L5
     */
    private String capabilityLevel;

    /**
     * 单题得分 1-10（1位小数）
     */
    private BigDecimal score;

    /**
     * 置信度 0-1
     */
    private BigDecimal confidence;

    /**
     * 评分理由
     */
    private String reasoning;

    /**
     * 回答亮点数组（JSON）
     */
    private String strengths;

    /**
     * 回答不足数组（JSON）
     */
    private String weaknesses;

    /**
     * 证据点数组（JSON）
     */
    private String evidence;

    private LocalDateTime createTime;

}
