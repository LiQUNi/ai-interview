package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.dto.UserCreateDTO;
import com.aiinterview.aiinterviewsystem.vo.UserVO;

public interface UserService {

    UserVO createUser(UserCreateDTO userCreateDTO);

}
