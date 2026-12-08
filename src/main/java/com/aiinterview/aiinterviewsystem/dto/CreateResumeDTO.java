package com.aiinterview.aiinterviewsystem.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 创建简历请求参数。
 * 归属用户由认证上下文决定（Service 内通过 CurrentUserProvider 获取），不属于业务输入。
 */
@Data
public class CreateResumeDTO {

    @NotBlank(message = "content不能为空")
    @Size(max = 16000, message = "简历内容长度不能超过16000个字符")
    private String content;

}
