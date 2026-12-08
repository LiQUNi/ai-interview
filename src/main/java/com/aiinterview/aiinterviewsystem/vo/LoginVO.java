package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

/**
 * 登录成功返回：JWT Token 与用户基础信息。
 */
@Data
public class LoginVO {

    private String token;

    private Long userId;

    private String username;

}
