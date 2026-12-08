package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CurrentUserProvider 纯单元测试：
 * 统一获取当前登录用户 id 的唯一入口。
 */
class CurrentUserProviderTests {

    private final CurrentUserProvider currentUserProvider = new CurrentUserProvider();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatedContext_returnsUserId() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(42L, null, List.of()));
        assertEquals(42L, currentUserProvider.getCurrentUserId());
    }

    @Test
    void emptyContext_throws() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                currentUserProvider::getCurrentUserId);
        assertTrue(e.getMessage().contains("未登录"));
    }

}
