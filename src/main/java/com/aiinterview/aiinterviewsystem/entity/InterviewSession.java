package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("interview_session")
public class InterviewSession {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long jobDescriptionVersionId;

    private Long resumeId;

    /**
     * 面试状态：INIT / WAIT_ANSWER / FOLLOW_UP / SWITCH / END
     * （QUESTION 与 ANALYZE 为调用内瞬态，不落库；详见 InterviewStatus）
     */
    private String status;

    private String currentSkill;

    private BigDecimal score;

    /**
     * 报告生成状态：0未生成 1生成中 2已生成 3生成失败
     * （与会话面试流程状态 status 相互独立；每场面试至多一份报告，不支持重新生成）
     */
    private Integer reportStatus;

    /**
     * 报告生成失败原因（仅保存固定安全摘要，不含异常原文；report_status=3 时非空）
     */
    private String reportErrorMessage;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private LocalDateTime endTime;

}
