package com.aiinterview.aiinterviewsystem.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 创建 JD 请求参数。
 * 归属用户由认证上下文决定（Service 内通过 CurrentUserProvider 获取），不属于业务输入。
 */
@Data
public class CreateJobDescriptionDTO {

    @NotBlank(message = "title不能为空")
    @Size(max = 100, message = "title长度不能超过100")
    private String title;

    @NotBlank(message = "content不能为空")
    @Size(max = 16000, message = "JD内容长度不能超过16000个字符")
    private String content;

}
