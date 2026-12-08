package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 单题评分 VO：message_id 可追溯到对应 ANALYSIS 消息。
 */
@Data
public class AnswerScoreVO {

    private Long id;

    private Long sessionId;

    private Long messageId;

    private String skill;

    private String capabilityLevel;

    private BigDecimal score;

    private BigDecimal confidence;

    private String reasoning;

    private List<String> strengths;

    private List<String> weaknesses;

    private List<String> evidence;

    private LocalDateTime createTime;

}
