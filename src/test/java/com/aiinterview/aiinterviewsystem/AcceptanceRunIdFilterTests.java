package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.budget.AiRunContext;
import com.aiinterview.aiinterviewsystem.config.AcceptanceRunIdFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.FilterChain;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2-C 验收 runId 过滤器测试：格式校验、上下文设置与清理、异常路径清理。
 */
class AcceptanceRunIdFilterTests {

    private final AcceptanceRunIdFilter filter = new AcceptanceRunIdFilter();

    @AfterEach
    void tearDown() {
        AiRunContext.clear();
    }

    @Test
    void validRunId_isSetDuringChainAndClearedAfter() throws Exception {
        String runId = UUID.randomUUID().toString();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(AcceptanceRunIdFilter.RUN_ID_HEADER, runId);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> observed = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> observed.set(AiRunContext.getRunId()));

        assertEquals(runId, observed.get());
        assertNull(AiRunContext.getRunId());
    }

    @Test
    void invalidRunId_returns400AndStopsChain() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(AcceptanceRunIdFilter.RUN_ID_HEADER, "not-a-uuid");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        FilterChain chain = (req, res) -> chainCalled.set(true);

        filter.doFilter(request, response, chain);

        assertEquals(400, response.getStatus());
        assertFalse(chainCalled.get());
        assertTrue(response.getContentAsString().contains("runId"));
        assertNull(AiRunContext.getRunId());
    }

    @Test
    void absentRunId_keepsContextNull() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> observed = new AtomicReference<>("unset");

        filter.doFilter(request, response, (req, res) -> observed.set(AiRunContext.getRunId()));

        assertNull(observed.get());
        assertNull(AiRunContext.getRunId());
    }

    @Test
    void contextIsClearedWhenChainThrows() {
        String runId = UUID.randomUUID().toString();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(AcceptanceRunIdFilter.RUN_ID_HEADER, runId);
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain chain = (req, res) -> {
            throw new IllegalStateException("boom");
        };

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> filter.doFilter(request, response, chain));
        assertNull(AiRunContext.getRunId());
    }

}
