package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.security.JwtAuthenticationFilter;
import com.aiinterview.aiinterviewsystem.security.JwtTokenProvider;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * JWT 认证过滤器纯单元测试：
 * 直接调用过滤器（MockFilterChain 不清空 SecurityContext），
 * 验证 token → SecurityContext 的写入行为。
 */
class JwtAuthenticationFilterTests {

    private JwtTokenProvider jwtTokenProvider;

    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        jwtTokenProvider = new JwtTokenProvider("test-only-jwt-secret-0123456789-abcdefghij", 86400);
        filter = new JwtAuthenticationFilter(jwtTokenProvider);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void runFilter(MockHttpServletRequest request) throws Exception {
        filter.doFilter(request, new MockHttpServletResponse(), new FilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                // 不继续链路，只观察 SecurityContext 写入结果
            }
        });
    }

    @Test
    void validToken_setsAuthenticationWithUserId() throws Exception {
        Long userId = 42L;
        String token = jwtTokenProvider.generateToken(userId, "test_user");

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);

        runFilter(request);

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        assertEquals(userId, authentication.getPrincipal(), "SecurityContext 应存在当前用户 id");
    }

    @Test
    void noHeader_leavesContextEmpty() throws Exception {
        runFilter(new MockHttpServletRequest());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void invalidToken_leavesContextEmpty() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer not-a-valid-token");
        runFilter(request);
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void wrongPrefix_leavesContextEmpty() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic abc");
        runFilter(request);
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

}
