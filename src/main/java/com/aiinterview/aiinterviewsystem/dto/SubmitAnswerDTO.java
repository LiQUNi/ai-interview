package com.aiinterview.aiinterviewsystem.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class SubmitAnswerDTO {

    @NotBlank(message = "content不能为空")
    @Size(max = 2000, message = "回答内容长度不能超过2000个字符")
    private String content;

}
