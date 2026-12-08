package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 薄弱点实体。
 * 同一用户同一技能最多一条活跃（非 CLOSED）记录（数据库生成列唯一约束保证）；
 * CLOSED 记录保留为历史，之后再次低分可开启新的薄弱点周期。
 */
@Data
@TableName("weak_point")
public class WeakPoint {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_IMPROVING = "IMPROVING";
    public static final String STATUS_CLOSED = "CLOSED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String skill;

    /**
     * 归一化技能身份（与 answer_score.skill_identity 同一口径、同一类型/字符集/排序规则）。
     * 历史 legacy 记录为 NULL，永久不参与新周期聚合，也不与新周期合并。
     */
    private String skillIdentity;

    /**
     * 薄弱点类型：CONCEPT / DEPTH / PROJECT_PRACTICE / COMMUNICATION
     */
    private String weaknessType;

    private String description;

    /**
     * 证据摘要（来自低分评分的 weaknesses / 证据）
     */
    private String evidenceSummary;

    /**
     * 状态：ACTIVE / IMPROVING / CLOSED
     */
    private String status;

    /**
     * 累计低分次数（score < 6）
     */
    private Integer lowScoreCount;

    /**
     * 累计改善次数（score > 7）
     */
    private Integer highScoreCount;

    /**
     * 连续通过次数（score >= 7，未通过即清零）
     */
    private Integer consecutivePassCount;

    /**
     * 最近关联评分ID（answer_score.id）
     */
    private Long lastScoreId;

    /**
     * 最近关联评分值
     */
    private BigDecimal lastScoreValue;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /**
     * 关闭时间；CLOSED 后再次低分以该时间之后的新评分开启新周期
     */
    private LocalDateTime closeTime;

    /**
     * 数据库生成列（只读，不参与 MyBatis-Plus 写入）
     */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private String activeKey;

    /**
     * 数据库生成列（只读，不参与 MyBatis-Plus 写入）：
     * {@code IF(status='CLOSED', NULL, skill_identity)}，由新唯一索引
     * {@code uk_user_active_identity(user_id, active_identity)} 保证
     * "同一用户同一技能身份最多一条非 CLOSED 记录"。
     */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private String activeIdentity;

}
