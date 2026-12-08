package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
public class InterviewSessionVO {

    private Long id;

    private Long userId;

    private Long jdVersionId;

    /**
     * 关联 JD 版本标题（列表展示用，由后端联查填充）
     */
    private String jdTitle;

    private Long resumeId;

    /**
     * 面试状态：INIT / WAIT_ANSWER / FOLLOW_UP / SWITCH / END
     */
    private String status;

    private String currentSkill;

    /**
     * 会话总分（报告生成时回填，null 表示尚未生成报告）
     */
    private BigDecimal score;

    /**
     * 报告生成状态：0未生成 1生成中 2已生成 3生成失败（任务状态管理）
     */
    private Integer reportStatus;

    /**
     * 报告生成失败原因（仅保存固定安全摘要，不含异常原文）
     */
    private String reportErrorMessage;

    private LocalDateTime createTime;

    private LocalDateTime endTime;

    /**
     * 已回答轮数（用户回答消息数）
     */
    private Integer answeredCount;

    /**
     * 已考察过的技能（去重）
     */
    private List<String> analyzedSkills;

}
