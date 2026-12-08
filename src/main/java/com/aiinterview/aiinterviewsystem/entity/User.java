package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("users")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    private String email;

    /**
     * BCrypt 密码哈希，禁止存明文；V1 遗留用户为 NULL。
     */
    private String password;

    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
