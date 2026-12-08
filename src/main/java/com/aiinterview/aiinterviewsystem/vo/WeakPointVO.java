package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 薄弱点 VO。
 */
@Data
public class WeakPointVO {

    private Long id;

    private Long userId;

    private String skill;

    /**
     * CONCEPT / DEPTH / PROJECT_PRACTICE / COMMUNICATION
     */
    private String weaknessType;

    private String description;

    private String evidenceSummary;

    /**
     * ACTIVE / IMPROVING / CLOSED
     */
    private String status;

    private Integer lowScoreCount;

    private Integer highScoreCount;

    private Integer consecutivePassCount;

    /**
     * 最近关联评分（answer_score.id / 分值）
     */
    private Long lastScoreId;

    private BigDecimal lastScoreValue;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private LocalDateTime closeTime;

}
