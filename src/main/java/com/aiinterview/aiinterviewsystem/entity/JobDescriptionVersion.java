package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("job_description_version")
public class JobDescriptionVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobDescriptionId;

    private Integer version;

    private String title;

    private String content;

    private Integer status;

    /** AI 解析失败原因：仅保存固定安全摘要，不含异常原文（任务状态管理） */
    private String errorMessage;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
