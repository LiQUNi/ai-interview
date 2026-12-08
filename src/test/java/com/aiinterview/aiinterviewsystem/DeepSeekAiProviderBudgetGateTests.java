package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetProperties;
import com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService;
import com.aiinterview.aiinterviewsystem.ai.budget.AiRunContext;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import com.aiinterview.aiinterviewsystem.ai.provider.DeepSeekAiProvider;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.deepseek.autoconfigure.DeepSeekConnectionProperties;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T2-C 真实调用边界预算门禁测试（Mock ChatModel，不代表真实 DeepSeek 调用）。
 *
 * <p>验证：计数紧邻 {@code chatModel.call()} 之前；API Key 失败不计入；
 * 预算拒绝发生在模型调用之前且不计入 B；模型抛异常仍计入 B。
 */
class DeepSeekAiProviderBudgetGateTests {

    private ChatModel chatModel;

    private DeepSeekConnectionProperties connectionProperties;

    private AiCallBudgetService budgetService;

    private String runId;

    @AfterEach
    void tearDown() {
        AiRunContext.clear();
    }

    @Test
    void budgetRejectsSecondCall_beforeModelInvocation() {
        prepare(1, true);
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("network down"));
        DeepSeekAiProvider provider = provider();

        AiRequestOptions options = AiRequestOptions.of(AiScene.JD_ANALYSIS);

        assertThrows(AiServiceException.class, () -> provider.callForJson("system", "user", options));

        AiServiceException rejected = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user", options));
        assertEquals(AiErrorType.BUDGET_EXCEEDED, rejected.getErrorType());
        assertFalse(rejected.isAttempted(), "预算拒绝不得记入 attempted");

        verify(chatModel, times(1)).call(any(Prompt.class));
        assertNotNull(budgetService.snapshot(runId));
        assertEquals(1, budgetService.snapshot(runId).globalAttempted());
    }

    @Test
    void modelException_stillCountedAsAttempt() {
        prepare(3, true);
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("upstream 502"));
        DeepSeekAiProvider provider = provider();

        assertThrows(AiServiceException.class, () -> provider.callForJson("system", "user",
                AiRequestOptions.of(AiScene.ANSWER_ANALYSIS)));

        assertEquals(1, budgetService.snapshot(runId).sceneAttempts().get("ANSWER_ANALYSIS"));
    }

    @Test
    void missingApiKey_notCounted() {
        /** 注意：chatModel 存在，但 API Key 缺失，应在预算计数之前失败。 */
        chatModel = mock(ChatModel.class);
        connectionProperties = new DeepSeekConnectionProperties();
        connectionProperties.setApiKey("");
        budgetService = new AiCallBudgetService(enabledProperties(3));
        runId = UUID.randomUUID().toString();
        AiRunContext.setRunId(runId);
        DeepSeekAiProvider provider = new DeepSeekAiProvider(chatModel, new JsonMapper(),
                connectionProperties, budgetService);

        AiServiceException exception = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user", AiRequestOptions.of(AiScene.JD_ANALYSIS)));

        assertEquals(AiErrorType.PROVIDER_CONFIG, exception.getErrorType());
        assertNull(budgetService.snapshot(runId));
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void missingScene_rejectedWithoutCounting() {
        prepare(3, true);
        DeepSeekAiProvider provider = provider();

        AiServiceException exception = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));

        assertEquals(AiErrorType.PROVIDER_CONFIG, exception.getErrorType());
        assertFalse(exception.isAttempted());
        assertNull(budgetService.snapshot(runId));
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void missingRunId_isNotCounted() {
        prepare(3, true);
        AiRunContext.clear();
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("network down"));
        DeepSeekAiProvider provider = provider();

        assertThrows(AiServiceException.class, () -> provider.callForJson("system", "user",
                AiRequestOptions.of(AiScene.JD_ANALYSIS)));

        assertNull(budgetService.snapshot(runId));
    }

    @Test
    void disabledBudget_neverRejects() {
        prepare(1, false);
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("network down"));
        DeepSeekAiProvider provider = provider();

        assertThrows(AiServiceException.class, () -> provider.callForJson("system", "user",
                AiRequestOptions.of(AiScene.JD_ANALYSIS)));
        assertThrows(AiServiceException.class, () -> provider.callForJson("system", "user",
                AiRequestOptions.of(AiScene.JD_ANALYSIS)));

        verify(chatModel, times(2)).call(any(Prompt.class));
        assertNull(budgetService.snapshot(runId));
    }

    private void prepare(int globalLimit, boolean enabled) {
        chatModel = mock(ChatModel.class);
        connectionProperties = new DeepSeekConnectionProperties();
        connectionProperties.setApiKey("test-key");
        AiBudgetProperties properties = enabledProperties(globalLimit);
        properties.setEnabled(enabled);
        budgetService = new AiCallBudgetService(properties);
        runId = UUID.randomUUID().toString();
        AiRunContext.setRunId(runId);
    }

    private AiBudgetProperties enabledProperties(int globalLimit) {
        AiBudgetProperties properties = new AiBudgetProperties();
        properties.setEnabled(true);
        properties.setGlobalLimit(globalLimit);
        for (AiScene scene : AiScene.values()) {
            properties.getSceneLimits().put(scene, globalLimit);
        }
        return properties;
    }

    private DeepSeekAiProvider provider() {
        return new DeepSeekAiProvider(chatModel, new JsonMapper(), connectionProperties, budgetService);
    }

}
