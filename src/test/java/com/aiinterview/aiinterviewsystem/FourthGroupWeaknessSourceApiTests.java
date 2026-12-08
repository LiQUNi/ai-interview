package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.entity.User;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 报告弱项结构化来源关联 API 测试（审计 F11-1）。
 *
 * <p>走真实 HTTP 链路（Controller → Service → 事务模板 → MySQL 测试库），
 * 来源 ID 使用数据库中真实存在的 ANALYSIS / ANSWER 消息ID，
 * 以证明"跨用户 / 跨 session / 无效链路 / 无评分"的来源确实被后端剔除，
 * 而不是只在 Mock 层模拟。
 */
class FourthGroupWeaknessSourceApiTests extends BaseFlowTest {

    private static final List<BigDecimal> ALL_SIX = List.of(
            new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
            new BigDecimal("6.0"), new BigDecimal("6.0"));

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Test
    void t1_validSourcesAreExposedWithDedupAndMultiWeaknessReuse() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);

        List<Map<String, Object>> sources = List.of(
                source("原理深度不足", ids.get(0), ids.get(0), ids.get(1)),
                source("项目细节不足", ids.get(0), ids.get(2)));
        generateReport(sessionId, ids, List.of("原理深度不足", "项目细节不足"), sources);

        JsonNode report = getReportJson(sessionId);
        JsonNode weaknessSources = report.get("weaknessSources");
        assertNotNull(weaknessSources);
        assertEquals(2, weaknessSources.size());

        assertEquals("原理深度不足", weaknessSources.get(0).get("weakness").asText());
        assertEquals(List.of(ids.get(0), ids.get(1)), longList(weaknessSources.get(0).get("sourceMessageIds")),
                "同一弱项内部来源ID必须去重");
        assertEquals("项目细节不足", weaknessSources.get(1).get("weakness").asText());
        assertEquals(List.of(ids.get(0), ids.get(2)), longList(weaknessSources.get(1).get("sourceMessageIds")),
                "一个来源可以关联多个不同弱项");

        // AI 综合弱项文本原样保留
        assertEquals(2, report.get("weaknesses").size());
        assertEquals("原理深度不足", report.get("weaknesses").get(0).asText());
    }

    @Test
    void t2_partiallyInvalidSourcesOnlyInvalidDropped() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);

        generateReport(sessionId, ids, List.of("原理深度不足"),
                List.of(source("原理深度不足", ids.get(1), 999_999_999L)));

        JsonNode weaknessSources = getReportJson(sessionId).get("weaknessSources");
        assertEquals(1, weaknessSources.size());
        assertEquals(List.of(ids.get(1)), longList(weaknessSources.get(0).get("sourceMessageIds")),
                "无效来源只剔除自身，不影响同弱项内的有效来源");
    }

    @Test
    void t3_allInvalidSourcesKeepAiWeaknessWithoutSourceEntry() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);

        generateReport(sessionId, ids, List.of("原理深度不足"),
                List.of(source("原理深度不足", 999_999_999L)));

        JsonNode report = getReportJson(sessionId);
        JsonNode weaknessSources = report.get("weaknessSources");
        assertTrue(weaknessSources.isArray());
        assertEquals(0, weaknessSources.size(), "全部来源无效时不保留来源条目");
        assertEquals(1, report.get("weaknesses").size(), "AI 综合弱项必须原样保留");
        assertEquals("原理深度不足", report.get("weaknesses").get(0).asText());
    }

    @Test
    void t4_crossSessionSourceIsRejected() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        Long foreignAnalysisId = createOtherSessionAnalysisId(testUserId);

        generateReport(sessionId, ids, List.of("原理深度不足"),
                List.of(source("原理深度不足", foreignAnalysisId, ids.get(0))));

        JsonNode weaknessSources = getReportJson(sessionId).get("weaknessSources");
        assertEquals(1, weaknessSources.size());
        assertEquals(List.of(ids.get(0)), longList(weaknessSources.get(0).get("sourceMessageIds")),
                "同一用户其他 session 的消息ID必须被剔除");
    }

    @Test
    void t5_crossUserSourceIsRejected() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        Long otherUserId = createOtherUser();
        Long foreignAnalysisId = createOtherSessionAnalysisId(otherUserId);

        generateReport(sessionId, ids, List.of("原理深度不足"),
                List.of(source("原理深度不足", foreignAnalysisId, ids.get(1))));

        JsonNode weaknessSources = getReportJson(sessionId).get("weaknessSources");
        assertEquals(1, weaknessSources.size());
        assertEquals(List.of(ids.get(1)), longList(weaknessSources.get(0).get("sourceMessageIds")),
                "其他用户的消息ID必须被剔除");
    }

    @Test
    void t6_nonAnalysisMessageIdIsRejected() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        Long answerMessageId = interviewMessageMapper.selectList(
                        new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                                .eq(InterviewMessage::getMessageType, "ANSWER")
                                .orderByAsc(InterviewMessage::getId))
                .get(0).getId();

        generateReport(sessionId, ids, List.of("原理深度不足"),
                List.of(source("原理深度不足", answerMessageId, ids.get(2))));

        JsonNode weaknessSources = getReportJson(sessionId).get("weaknessSources");
        assertEquals(1, weaknessSources.size());
        assertEquals(List.of(ids.get(2)), longList(weaknessSources.get(0).get("sourceMessageIds")),
                "ANSWER 消息ID不属于有效 QUESTION→ANSWER→ANALYSIS 链路，必须被剔除");
    }

    @Test
    void t7_historicalReportWithoutColumnValueReturnsNull() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        generateReport(sessionId, ids, List.of("原理深度不足"),
                List.of(source("原理深度不足", ids.get(0))));

        // 模拟历史报告：该列上线前生成，值为 NULL
        sessionSummaryMapper.update(null, new LambdaUpdateWrapper<SessionSummary>()
                .eq(SessionSummary::getSessionId, Long.valueOf(sessionId))
                .set(SessionSummary::getWeaknessSources, null));

        JsonNode report = getReportJson(sessionId);
        JsonNode weaknessSources = report.get("weaknessSources");
        assertTrue(weaknessSources == null || weaknessSources.isNull(),
                "历史报告没有来源数据时必须返回 null，不能返回空数组");
        assertNotNull(report.get("weaknesses"));
    }

    @Test
    void t8_malformedSourceEntriesDoNotBlockReportSave() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);

        List<Map<String, Object>> malformed = new ArrayList<>();
        Map<String, Object> nullWeakness = new LinkedHashMap<>();
        nullWeakness.put("weakness", null);
        nullWeakness.put("sourceMessageIds", List.of(ids.get(0)));
        malformed.add(nullWeakness);
        malformed.add(source("   ", ids.get(1)));
        Map<String, Object> missingIds = new LinkedHashMap<>();
        missingIds.put("weakness", "原理深度不足");
        malformed.add(missingIds);
        malformed.add(new LinkedHashMap<>());

        generateReport(sessionId, ids, List.of("原理深度不足"), malformed);

        JsonNode report = getReportJson(sessionId);
        assertEquals(0, report.get("weaknessSources").size(), "非法来源条目全部丢弃");
        assertEquals(0, new BigDecimal("6.00").compareTo(report.get("totalScore").decimalValue()),
                "来源数据不完整不得阻断报告保存");
        assertEquals(1, report.get("weaknesses").size());
    }

    // ==================== 辅助方法 ====================

    private void generateReport(String sessionId, List<Long> ids, List<String> weaknesses,
                                List<Map<String, Object>> sources) throws Exception {
        fakeChatModel.enqueueResponses(evaluationResponse(ids, List.of(
                new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0")),
                ALL_SIX, weaknesses, sources));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(2));
    }

    private JsonNode getReportJson(String sessionId) throws Exception {
        String response = mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("data");
    }

    private Map<String, Object> source(String weakness, Long... ids) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("weakness", weakness);
        item.put("sourceMessageIds", List.of(ids));
        return item;
    }

    private List<Long> longList(JsonNode array) {
        List<Long> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asLong()));
        return values;
    }

    /**
     * 为指定用户创建另一场已结束会话（含一轮完整三元组），返回其 ANALYSIS 消息ID。
     * 用于验证跨 session / 跨用户来源必须被剔除。
     */
    private Long createOtherSessionAnalysisId(Long ownerUserId) {
        LocalDateTime now = LocalDateTime.now();
        InterviewSession other = new InterviewSession();
        other.setUserId(ownerUserId);
        other.setJobDescriptionVersionId(jdVersionId);
        other.setResumeId(resumeId);
        other.setStatus("END");
        other.setEndTime(now);
        other.setCreateTime(now);
        other.setUpdateTime(now);
        interviewSessionMapper.insert(other);

        InterviewMessage question = new InterviewMessage();
        question.setSessionId(other.getId());
        question.setRole("AI");
        question.setMessageType("QUESTION");
        question.setSkill("Java");
        question.setLevel("L2");
        question.setContent("另一场会话的问题");
        question.setStructuredData("{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\"}");
        question.setCreateTime(now);
        interviewMessageMapper.insert(question);

        InterviewMessage answer = new InterviewMessage();
        answer.setSessionId(other.getId());
        answer.setRole("USER");
        answer.setMessageType("ANSWER");
        answer.setContent("另一场会话的回答");
        answer.setCreateTime(now.plusSeconds(1));
        interviewMessageMapper.insert(answer);

        InterviewMessage analysis = new InterviewMessage();
        analysis.setSessionId(other.getId());
        analysis.setRole("AI");
        analysis.setMessageType("ANALYSIS");
        analysis.setSkill("Java");
        analysis.setLevel("L2");
        analysis.setContent("另一场会话的分析");
        analysis.setStructuredData("{\"currentSkill\":\"Java\",\"capabilityLevel\":\"L2\",\"answerSummary\":\"摘要\",\"evidence\":[],\"evidenceSufficiency\":\"SUFFICIENT\",\"strengths\":[],\"gaps\":[],\"suggestedNextAction\":\"END\",\"followUpDirection\":null,\"nextSkill\":null,\"nextLevel\":null}");
        analysis.setCreateTime(now.plusSeconds(2));
        interviewMessageMapper.insert(analysis);
        return analysis.getId();
    }

    private Long createOtherUser() {
        LocalDateTime now = LocalDateTime.now();
        User other = new User();
        other.setUsername("weakness_source_other_" + System.nanoTime());
        other.setEmail(null);
        other.setPassword("x");
        other.setDeleted(0);
        other.setCreateTime(now);
        other.setUpdateTime(now);
        userMapper.insert(other);
        return other.getId();
    }

}
