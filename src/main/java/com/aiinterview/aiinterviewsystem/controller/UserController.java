package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.dto.UserCreateDTO;
import com.aiinterview.aiinterviewsystem.service.UserService;
import com.aiinterview.aiinterviewsystem.vo.UserVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping
    public Result<UserVO> createUser(@Valid @RequestBody UserCreateDTO userCreateDTO) {
        return Result.success(userService.createUser(userCreateDTO));
    }

}
