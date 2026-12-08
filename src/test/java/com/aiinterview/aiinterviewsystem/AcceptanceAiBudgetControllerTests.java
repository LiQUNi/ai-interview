package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetProperties;
import com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService;
import com.aiinterview.aiinterviewsystem.controller.AcceptanceAiBudgetController;
import com.aiinterview.aiinterviewsystem.common.Result;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2-C 验收预算查询接口测试：独立控制凭据、runId 校验、结果可读。
 */
class AcceptanceAiBudgetControllerTests {

    private static final String TOKEN = "acceptance-control-token-for-test";

    @Test
    void validTokenAndRunId_returnsSnapshot() {
        AiCallBudgetService service = service(10);
        String runId = UUID.randomUUID().toString();
        service.tryAcquire(runId, AiScene.EVALUATION);
        AcceptanceAiBudgetController controller = new AcceptanceAiBudgetController(service, TOKEN);

        ResponseEntity<Result<com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetSnapshot>> response =
                controller.getBudget(TOKEN, runId);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertNotNull(response.getBody().getData());
        assertEquals(1, response.getBody().getData().globalAttempted());
        assertEquals(1, response.getBody().getData().sceneAttempts().get("EVALUATION"));
    }

    @Test
    void wrongOrMissingToken_unauthorized() {
        AcceptanceAiBudgetController controller = new AcceptanceAiBudgetController(service(10), TOKEN);
        String runId = UUID.randomUUID().toString();
        service(10).tryAcquire(runId, AiScene.EVALUATION);

        assertEquals(HttpStatus.UNAUTHORIZED, controller.getBudget("wrong", runId).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, controller.getBudget(null, runId).getStatusCode());
    }

    @Test
    void missingConfiguredToken_serviceUnavailable() {
        AcceptanceAiBudgetController controller = new AcceptanceAiBudgetController(service(10), "");

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                controller.getBudget("anything", UUID.randomUUID().toString()).getStatusCode());
    }

    @Test
    void invalidOrUnknownRunId_rejected() {
        AcceptanceAiBudgetController controller = new AcceptanceAiBudgetController(service(10), TOKEN);

        assertEquals(HttpStatus.BAD_REQUEST, controller.getBudget(TOKEN, "not-a-uuid").getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, controller.getBudget(TOKEN, null).getStatusCode());

        ResponseEntity<Result<com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetSnapshot>> unknown =
                controller.getBudget(TOKEN, UUID.randomUUID().toString());
        assertEquals(HttpStatus.NOT_FOUND, unknown.getStatusCode());
        assertTrue(unknown.getBody().getMessage().contains("未找到"));
    }

    private AiCallBudgetService service(int globalLimit) {
        AiBudgetProperties properties = new AiBudgetProperties();
        properties.setEnabled(true);
        properties.setGlobalLimit(globalLimit);
        return new AiCallBudgetService(properties);
    }

}
