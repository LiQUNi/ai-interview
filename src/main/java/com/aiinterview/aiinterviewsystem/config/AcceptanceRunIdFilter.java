package com.aiinterview.aiinterviewsystem.config;

import com.aiinterview.aiinterviewsystem.ai.budget.AiRunContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 验收 runId 请求头过滤器（T2-C）。
 *
 * <p>仅在 {@code acceptance} profile 且 {@code ai.budget.enabled=true} 时注册：
 * <ul>
 *   <li>读取专用请求头 {@value #RUN_ID_HEADER}，严格校验 UUID 格式；</li>
 *   <li>格式非法直接返回 400，不进入业务链路；</li>
 *   <li>未携带该头时保持无上下文（系统任务不会被伪装成某个验收 run）；</li>
 *   <li>请求结束后必定清理线程上下文，避免线程复用串用 runId。</li>
 * </ul>
 *
 * <p>该头只用于预算统计，不作为身份认证或授权依据。
 */
@Component
@Profile("acceptance")
@ConditionalOnProperty(prefix = "ai.budget", name = "enabled", havingValue = "true")
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AcceptanceRunIdFilter extends OncePerRequestFilter {

    public static final String RUN_ID_HEADER = "X-Acceptance-Run-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String runId = request.getHeader(RUN_ID_HEADER);
        if (runId != null && !AiRunContext.isValidRunId(runId)) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"code\":400,\"message\":\"验收 runId 格式非法，必须是标准 UUID\",\"data\":null}");
            return;
        }
        try {
            AiRunContext.setRunId(runId);
            filterChain.doFilter(request, response);
        } finally {
            AiRunContext.clear();
        }
    }

}
