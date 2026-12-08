package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetSnapshot;
import com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService;
import com.aiinterview.aiinterviewsystem.ai.budget.AiRunContext;
import com.aiinterview.aiinterviewsystem.common.Result;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 验收 AI 预算查询接口（T2-C）。
 *
 * <p>仅 {@code acceptance} profile 且预算功能启用时存在；由独立控制凭据保护，
 * 不复用业务 JWT、不暴露给普通用户。返回口径 B（进入真实模型调用边界的尝试数）。
 *
 * <p>安全约束：
 * <ul>
 *   <li>控制凭据来自 {@code ACCEPTANCE_CONTROL_TOKEN}，未配置时接口拒绝服务；</li>
 *   <li>使用常量时间比较，避免时序侧信道；</li>
 *   <li>只能按 runId 查询计数，读不到任何业务数据；</li>
 *   <li>runId 仅作为统计键，不作为授权依据。</li>
 * </ul>
 */
@RestController
@Profile("acceptance")
@ConditionalOnProperty(prefix = "ai.budget", name = "enabled", havingValue = "true")
@RequestMapping("/acceptance")
public class AcceptanceAiBudgetController {

    /** 独立验收控制凭据请求头（与业务 JWT 完全分离） */
    public static final String CONTROL_TOKEN_HEADER = "X-Acceptance-Control-Token";

    /** 验收运行标识请求头（与 AcceptanceRunIdFilter 保持同一名称） */
    public static final String RUN_ID_HEADER = "X-Acceptance-Run-Id";

    private final AiCallBudgetService budgetService;

    private final String controlToken;

    public AcceptanceAiBudgetController(AiCallBudgetService budgetService,
                                        @Value("${acceptance.control.token:}") String controlToken) {
        this.budgetService = budgetService;
        this.controlToken = controlToken;
    }

    @GetMapping("/ai-budget")
    public ResponseEntity<Result<AiBudgetSnapshot>> getBudget(
            @RequestHeader(value = CONTROL_TOKEN_HEADER, required = false) String token,
            @RequestHeader(value = RUN_ID_HEADER, required = false) String runId) {
        if (controlToken == null || controlToken.isBlank()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Result.error(503, "验收控制凭据未配置，预算查询不可用"));
        }
        if (token == null || !constantTimeEquals(token, controlToken)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Result.error(401, "验收控制凭据校验失败"));
        }
        if (!AiRunContext.isValidRunId(runId)) {
            return ResponseEntity.badRequest()
                    .body(Result.error(400, "缺少或非法的验收 runId"));
        }
        AiBudgetSnapshot snapshot = budgetService.snapshot(runId);
        if (snapshot == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Result.error(404, "未找到该 runId 的预算计数"));
        }
        return ResponseEntity.ok(Result.success(snapshot));
    }

    private static boolean constantTimeEquals(String actual, String expected) {
        return MessageDigest.isEqual(
                actual.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

}
