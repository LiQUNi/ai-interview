package com.aiinterview.aiinterviewsystem.vo;

import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnswerAnalysisResult;
import lombok.Data;

@Data
public class SubmitAnswerResultVO {

    private Long sessionId;

    /**
     * 分析后的新状态：FOLLOW_UP / SWITCH / END
     */
    private String status;

    /**
     * 结构化回答分析结果
     */
    private AnswerAnalysisResult analysis;

}
