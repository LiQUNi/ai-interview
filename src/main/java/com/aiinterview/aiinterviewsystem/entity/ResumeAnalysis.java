package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("resume_analysis")
public class ResumeAnalysis {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long resumeId;

    private Integer status;

    // 结构化 JSON 字符串；写入前由 Service 用 JsonMapper 序列化保证合法，读取后解析回对象
    private String analysisResult;

    private String modelName;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
