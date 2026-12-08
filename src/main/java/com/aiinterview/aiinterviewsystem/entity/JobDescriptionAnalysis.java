package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("job_description_analysis")
public class JobDescriptionAnalysis {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobDescriptionVersionId;

    private Integer status;

    // 第一阶段先以 String 保存结构化 JSON，后续再决定是否引入 JSON 序列化框架
    private String analysisResult;

    private String modelName;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
