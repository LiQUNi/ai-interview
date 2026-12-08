package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;

@Data
public class InterviewMessageVO {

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

    private String skill;

    private String level;

    private String content;

    /**
     * 结构化附加数据：问题消息为问题元信息，分析消息为完整回答分析结果
     */
    private JsonNode structuredData;

    private LocalDateTime createTime;

}
