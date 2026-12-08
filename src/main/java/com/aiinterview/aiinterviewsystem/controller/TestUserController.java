package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.dto.CreateUserDTO;
import com.aiinterview.aiinterviewsystem.service.TestUserService;
import com.aiinterview.aiinterviewsystem.vo.TestUserVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/user")
public class TestUserController {

    private final TestUserService testUserService;

    public TestUserController(TestUserService testUserService) {
        this.testUserService = testUserService;
    }

    @GetMapping("/{id}")
    public Result<TestUserVO> getUser(@PathVariable Long id) {
        return Result.success(testUserService.getUserVOById(id));
    }

    @PostMapping
    public Result<CreateUserDTO> createUser(@Valid @RequestBody CreateUserDTO createUserDTO) {
        // 当前任务只验证参数，暂不连接数据库，原样返回
        return Result.success(createUserDTO);
    }

}
