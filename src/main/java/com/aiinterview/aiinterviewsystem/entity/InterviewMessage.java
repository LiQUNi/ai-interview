package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("interview_message")
public class InterviewMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;

    /**
     * 消息角色：AI / USER
     */
    private String role;

    /**
     * 消息类型：QUESTION 问题 / ANSWER 回答 / ANALYSIS 分析
     */
    private String messageType;

    /**
     * 关联技能（问题与分析消息）
     */
    private String skill;

    /**
     * 能力层级 L1-L5（问题与分析消息）
     */
    private String level;

    private String content;

    /**
     * 结构化附加数据：问题消息为问题元信息，分析消息为完整回答分析结果
     */
    private String structuredData;

    private LocalDateTime createTime;

}
