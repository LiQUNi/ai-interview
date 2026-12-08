package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.dto.LoginDTO;
import com.aiinterview.aiinterviewsystem.dto.RegisterDTO;
import com.aiinterview.aiinterviewsystem.service.AuthService;
import com.aiinterview.aiinterviewsystem.vo.LoginVO;
import com.aiinterview.aiinterviewsystem.vo.UserVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口：注册、登录。
 * 只负责参数接收与校验，密码加密等逻辑在 Service 层。
 */
@RestController
@RequestMapping("/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    public Result<UserVO> register(@Valid @RequestBody RegisterDTO registerDTO) {
        return Result.success(authService.register(registerDTO));
    }

    @PostMapping("/login")
    public Result<LoginVO> login(@Valid @RequestBody LoginDTO loginDTO) {
        return Result.success(authService.login(loginDTO));
    }

}
