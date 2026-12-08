package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.entity.TestUser;
import com.aiinterview.aiinterviewsystem.mapper.TestUserMapper;
import com.aiinterview.aiinterviewsystem.service.TestUserService;
import com.aiinterview.aiinterviewsystem.vo.TestUserVO;
import org.springframework.stereotype.Service;

@Service
public class TestUserServiceImpl implements TestUserService {

    private final TestUserMapper testUserMapper;

    public TestUserServiceImpl(TestUserMapper testUserMapper) {
        this.testUserMapper = testUserMapper;
    }

    @Override
    public TestUserVO getUserVOById(Long id) {
        TestUser user = testUserMapper.selectById(id);
        if (user == null) {
            return null;
        }
        // Entity 属于数据层，VO 属于接口层，对外只暴露 VO；字段少时手动转换即可
        TestUserVO vo = new TestUserVO();
        vo.setId(user.getId());
        vo.setName(user.getName());
        return vo;
    }

}
