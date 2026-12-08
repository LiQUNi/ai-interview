package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 报告接口用户数据隔离集成测试：
 * 用户 A（BaseFlowTest 注册的测试用户）生成报告后，
 * 用户 B 查询报告、查询评分、触发生成一律被拒绝，且不会触发 AI 调用、报告写库与薄弱点更新。
 */
class ReportIsolationApiTests extends BaseFlowTest {

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    private String tokenB;

    private Long userIdB;

    @BeforeEach
    void setUpUserB() throws Exception {
        String username = "report_iso_b_" + System.nanoTime();
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", username, "password", "123456"))))
                .andExpect(status().isOk());
        MvcResult login = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", username, "password", "123456"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = jsonMapper.readTree(login.getResponse().getContentAsString()).get("data");
        tokenB = data.get("token").asText();
        userIdB = data.get("userId").asLong();
    }

    @Test
    void userA_canQueryOwnReport() throws Exception {
        String sessionId = completeSessionWithReport(
                new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"));

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.sessionId").value(Long.valueOf(sessionId)));

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/scores")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));
    }

    @Test
    void userB_cannotGetUserAReport() throws Exception {
        String sessionId = completeSessionWithReport(
                new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"));

        mockMvc.perform(get("/interview-sessions/" + sessionId + "/report")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void userB_cannotGetUserAScores() throws Exception {
        String sessionId = completeSessionWithReport(
                new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"));

        mockMvc.perform(get("/interview-sessions/" + sessionId + "/scores")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

    @Test
    void userB_cannotGenerateReportForUserA_noAiCall_noWrites() throws Exception {
        // A 完成一场面试（END），报告尚未生成
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);

        // 若 B 的请求错误地通过了归属校验，将消费该入队响应并写库
        fakeChatModel.reset();
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0")),
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
                        new BigDecimal("6.0"), new BigDecimal("6.0"))));
        int weakPointsBefore = Math.toIntExact(weakPointMapper.selectCount(
                new LambdaQueryWrapper<WeakPoint>().eq(WeakPoint::getUserId, testUserId)));

        mockMvc.perform(post("/interview-sessions/" + sessionId + "/report")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));

        // 副作用断言：AI 未被调用、报告/评分未写入、薄弱点未更新
        assertEquals(0, fakeChatModel.getCallCount(), "越权生成不得触发 AI 调用");
        assertEquals(0, sessionSummaryMapper.selectCount(
                new LambdaQueryWrapper<SessionSummary>().eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));
        assertEquals(0, answerScoreMapper.selectCount(
                new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getSessionId, Long.valueOf(sessionId))));
        assertEquals(weakPointsBefore, Math.toIntExact(weakPointMapper.selectCount(
                new LambdaQueryWrapper<WeakPoint>().eq(WeakPoint::getUserId, testUserId))));
        assertEquals(0, interviewSessionMapper.selectById(Long.valueOf(sessionId)).getReportStatus(),
                "越权生成不得改变报告状态");
    }

    @Test
    void userB_sessionNotFound_sameSemantics() throws Exception {
        mockMvc.perform(post("/interview-sessions/999999/report")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("面试会话不存在"));
    }

}
