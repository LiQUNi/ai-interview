package com.aiinterview.aiinterviewsystem.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 创建面试会话请求参数。
 * 归属用户由认证上下文决定（Service 内通过 CurrentUserProvider 获取），不属于业务输入。
 */
@Data
public class CreateInterviewSessionDTO {

    @NotNull(message = "jdVersionId不能为空")
    private Long jdVersionId;

    @NotNull(message = "resumeId不能为空")
    private Long resumeId;

}
