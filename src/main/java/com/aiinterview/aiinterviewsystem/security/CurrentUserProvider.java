package com.aiinterview.aiinterviewsystem.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * 当前登录用户统一入口：
 * 业务层获取当前用户一律通过本组件，禁止自行解析 JWT / 读取 Header / 解析 userId。
 */
@Component
public class CurrentUserProvider {

    /**
     * 获取当前登录用户 id。
     *
     * @throws IllegalStateException 当前请求未认证（正常流程中会被安全链路拦截，不会到达业务层）
     */
    public Long getCurrentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof Long userId)) {
            throw new IllegalStateException("当前用户未登录");
        }
        return userId;
    }

}
