package com.aiinterview.aiinterviewsystem.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class CreateUserDTO {

    @NotBlank(message = "name不能为空")
    private String name;

}
