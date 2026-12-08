package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.dto.UserCreateDTO;
import com.aiinterview.aiinterviewsystem.entity.User;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
import com.aiinterview.aiinterviewsystem.service.UserService;
import com.aiinterview.aiinterviewsystem.vo.UserVO;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
public class UserServiceImpl implements UserService {

    private final UserMapper userMapper;

    public UserServiceImpl(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @Override
    public UserVO createUser(UserCreateDTO userCreateDTO) {
        User user = new User();
        user.setUsername(userCreateDTO.getUsername());
        user.setEmail(userCreateDTO.getEmail());
        // deleted 不设置，插入时省略该列，由数据库默认值 0 填充
        LocalDateTime now = LocalDateTime.now();
        user.setCreateTime(now);
        user.setUpdateTime(now);
        userMapper.insert(user);
        // 插入后 MyBatis-Plus 会把自增主键回填到 user.id
        UserVO vo = new UserVO();
        vo.setId(user.getId());
        vo.setUsername(user.getUsername());
        vo.setEmail(user.getEmail());
        return vo;
    }

}
