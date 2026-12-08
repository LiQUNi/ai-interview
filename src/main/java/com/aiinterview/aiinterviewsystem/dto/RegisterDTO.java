package com.aiinterview.aiinterviewsystem.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 用户注册请求参数。
 */
@Data
public class RegisterDTO {

    @NotBlank(message = "username不能为空")
    @Size(max = 50, message = "username长度不能超过50")
    private String username;

    @NotBlank(message = "password不能为空")
    @Size(max = 64, message = "password长度不能超过64")
    private String password;

}
