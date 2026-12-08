package com.aiinterview.aiinterviewsystem.vo;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class JobDescriptionAnalysisVO {

    private Long id;

    private Long jobDescriptionVersionId;

    /**
     * 分析状态：0分析中 1分析成功 2分析失败
     */
    private Integer status;

    /**
     * 结构化分析结果（响应中已解析为对象，而非 JSON 字符串）
     */
    private JdAnalysisResult analysisResult;

    private String modelName;

    private LocalDateTime createTime;

}
