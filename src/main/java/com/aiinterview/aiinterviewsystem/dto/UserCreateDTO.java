package com.aiinterview.aiinterviewsystem.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UserCreateDTO {

    @NotBlank(message = "username不能为空")
    @Size(max = 50, message = "username长度不能超过50")
    private String username;

    @Email(message = "email格式不正确")
    @Size(max = 100, message = "email长度不能超过100")
    private String email;

}
