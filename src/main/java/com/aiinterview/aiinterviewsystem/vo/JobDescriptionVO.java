package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class JobDescriptionVO {

    private Long id;

    private Long userId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private JobDescriptionVersionVO latestVersion;

}
