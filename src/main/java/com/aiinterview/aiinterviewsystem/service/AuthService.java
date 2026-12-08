package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.dto.LoginDTO;
import com.aiinterview.aiinterviewsystem.dto.RegisterDTO;
import com.aiinterview.aiinterviewsystem.vo.LoginVO;
import com.aiinterview.aiinterviewsystem.vo.UserVO;

/**
 * 认证服务：用户注册、登录等认证相关能力。
 * 认证逻辑独立于业务 Service，业务代码不直接解析用户身份。
 */
public interface AuthService {

    /**
     * 用户注册：密码 BCrypt 加密后入库，用户名重复时抛出 IllegalArgumentException。
     */
    UserVO register(RegisterDTO registerDTO);

    /**
     * 用户登录：校验用户名与密码，成功返回 JWT Token；
     * 用户名不存在或密码错误统一抛出 IllegalArgumentException("用户名或密码错误")。
     */
    LoginVO login(LoginDTO loginDTO);

}
