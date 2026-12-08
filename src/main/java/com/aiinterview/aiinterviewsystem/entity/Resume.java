package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("resume")
public class Resume {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String content;

    private Integer deleted;

    /** AI 解析状态：0待解析 1解析中 2解析完成 3解析失败（任务状态管理） */
    private Integer status;

    /** AI 解析失败原因：仅保存固定安全摘要，不含异常原文（任务状态管理） */
    private String errorMessage;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
