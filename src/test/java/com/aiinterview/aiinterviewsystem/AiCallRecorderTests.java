package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.service.AiCallLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AiCallRecorder 纯单元测试（不启动 Spring 上下文）：
 * 使用 AiCallLogService 内存桩与 AiProvider 桩验证——
 * 成功/失败字段组装、空元数据处理、attempted 语义、Provider 兜底、
 * 以及记录过程异常一律不外抛（不覆盖原业务异常、不破坏业务成功路径）。
 */
class AiCallRecorderTests {

    /** 内存桩：捕获最近一次 record 调用，可编程抛异常 */
    private static class StubLogService implements AiCallLogService {

        final List<AiCallLog> recorded = new ArrayList<>();

        RuntimeException failure;

        @Override
        public void record(AiCallLog log) {
            if (failure != null) {
                throw failure;
            }
            recorded.add(log);
        }

    }

    private static class StubProvider implements AiProvider {

        @Override
        public AiCallResult callForJson(String systemPrompt, String userContent) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String providerName() {
            return "stub";
        }

    }

    private StubLogService logService;

    private AiCallRecorder recorder;

    @BeforeEach
    void setUp() {
        logService = new StubLogService();
        recorder = new AiCallRecorder(logService, new StubProvider());
    }

    private static AiCallResult call(String provider, String model, Integer prompt, Integer completion, Integer total) {
        return AiCallResult.of(new JsonMapper().createObjectNode().put("ok", true),
                provider, model, prompt, completion, total);
    }

    @Test
    void recordSuccess_buildsLogWithStatusAndMetadata() {
        LocalDateTime start = LocalDateTime.now().withNano(0);
        recorder.recordSuccess(AiCallRecorder.SCENE_JD_ANALYSIS, 7L,
                AiCallRecorder.BUSINESS_TYPE_JD_VERSION, 42L,
                call("deepseek", "deepseek-chat", 100, 200, 300), start);

        assertEquals(1, logService.recorded.size());
        AiCallLog log = logService.recorded.get(0);
        assertEquals(AiCallLog.STATUS_SUCCESS, log.getStatus());
        assertEquals("JD_ANALYSIS", log.getScene());
        assertEquals(7L, log.getUserId());
        assertEquals("JD_VERSION", log.getBusinessType());
        assertEquals(42L, log.getBusinessId());
        assertEquals("deepseek", log.getProvider());
        assertEquals("deepseek-chat", log.getModel());
        assertEquals(100, log.getPromptTokens());
        assertEquals(200, log.getCompletionTokens());
        assertEquals(300, log.getTotalTokens());
        assertEquals(start, log.getStartTime());
        assertEquals(log.getEndTime(), log.getCreateTime(), "end 与 create 为记录时刻");
        assertNull(log.getErrorType());
        assertNull(log.getErrorMessage());
    }

    @Test
    void recordFailure_typedException_buildsLogWithErrorTypeAndMetadata() {
        LocalDateTime start = LocalDateTime.now().withNano(0);
        AiServiceException e = new AiServiceException(AiErrorType.API_ERROR, "AI调用失败：401 Unauthorized")
                .withMetadata("deepseek", null, null, null, null);
        recorder.recordFailure(AiCallRecorder.SCENE_JD_ANALYSIS, 7L,
                AiCallRecorder.BUSINESS_TYPE_JD_VERSION, 42L, e, null, start);

        assertEquals(1, logService.recorded.size());
        AiCallLog log = logService.recorded.get(0);
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("API_ERROR", log.getErrorType());
        assertEquals("AI调用失败：401 Unauthorized", log.getErrorMessage());
        assertEquals("deepseek", log.getProvider());
        assertNull(log.getModel(), "未知模型保持 null");
        assertNull(log.getPromptTokens());
    }

    @Test
    void recordFailure_unattemptedException_isSkipped() {
        // 旧构造器（attempted=false）：调用未发起（如上下文序列化失败），不记录日志
        AiServiceException notAttempted = new AiServiceException("问题生成上下文序列化失败");
        recorder.recordFailure(AiCallRecorder.SCENE_QUESTION_GENERATION, 7L,
                AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, 42L, notAttempted, null,
                LocalDateTime.now().withNano(0));

        assertTrue(logService.recorded.isEmpty(), "未进入调用尝试的异常不得产生日志");
    }

    @Test
    void recordFailure_fallsBackToOutcomeMetadata() {
        // 业务校验失败（异常未携带元数据）但 outcome 可用：记录仍带出模型/Token
        LocalDateTime start = LocalDateTime.now().withNano(0);
        AiServiceException e = new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                "AI评分结果与面试记录不一致");
        AiResult<?> outcome = AiResult.of(new Object(),
                call("deepseek", "deepseek-chat", 100, 200, 300));

        recorder.recordFailure(AiCallRecorder.SCENE_EVALUATION, 7L,
                AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, 42L, e, outcome, start);

        AiCallLog log = logService.recorded.get(0);
        assertEquals("BUSINESS_VALIDATION", log.getErrorType());
        assertEquals("deepseek", log.getProvider());
        assertEquals("deepseek-chat", log.getModel());
        assertEquals(100, log.getPromptTokens());
        assertEquals(200, log.getCompletionTokens());
        assertEquals(300, log.getTotalTokens());
    }

    @Test
    void recordFailure_withoutAnyMetadata_providerFallsBackToProviderName() {
        // 无异常元数据、无 outcome：provider 兜底取当前装配 Provider 标识（列 NOT NULL）
        recorder.recordFailure(AiCallRecorder.SCENE_JD_ANALYSIS, 7L,
                AiCallRecorder.BUSINESS_TYPE_JD_VERSION, 42L,
                AiErrorType.UNEXPECTED, new IllegalStateException("boom"), null,
                LocalDateTime.now().withNano(0));

        AiCallLog log = logService.recorded.get(0);
        assertEquals("UNEXPECTED", log.getErrorType());
        assertEquals("stub", log.getProvider(), "无任何元数据时兜底取 Provider 标识");
        assertNull(log.getModel());
        assertNull(log.getPromptTokens());
    }

    @Test
    void recorder_neverThrows_whenLogServiceFails() {
        logService.failure = new IllegalStateException("DB down");
        LocalDateTime start = LocalDateTime.now().withNano(0);

        assertDoesNotThrow(() -> recorder.recordSuccess(AiCallRecorder.SCENE_JD_ANALYSIS, 7L,
                AiCallRecorder.BUSINESS_TYPE_JD_VERSION, 42L,
                call("deepseek", null, null, null, null), start),
                "成功日志组装/写入失败不得外抛");

        AiServiceException e = new AiServiceException(AiErrorType.API_ERROR, "AI调用失败");
        assertDoesNotThrow(() -> recorder.recordFailure(AiCallRecorder.SCENE_JD_ANALYSIS, 7L,
                        AiCallRecorder.BUSINESS_TYPE_JD_VERSION, 42L, e, null, start),
                "失败日志组装/写入失败不得外抛（不覆盖原始业务异常）");
        assertTrue(logService.recorded.isEmpty(), "写入失败时不应留下记录");
    }

}
