package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("test_user")
public class TestUser {

    private Long id;
    private String name;

}
