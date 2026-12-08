package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第一组阶段 E 的端到端验收：报告中的技能覆盖语义与证据充分性（审计 F-02 / F-04）。
 *
 * <p>锁定：
 * <ol>
 *   <li>T-27：手动结束时 high 技能未全覆盖 → 报告 complete=false 并列出未覆盖技能；</li>
 *   <li>T-34：INSUFFICIENT 的回答计入覆盖，覆盖完成即可结束；</li>
 *   <li>T-42：手动结束与覆盖完成同时发生 → 最终 END，报告 complete 与实际覆盖一致；</li>
 *   <li>T-35b：后端不改写 AI 给出的 confidence，只按 HALF_UP 保留三位小数落库。</li>
 * </ol>
 */
class FirstGroupReportCoverageApiTests extends BaseFlowTest {

    private static final String QUESTION_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"%s","question":"请介绍 %s 的实现细节","questionType":"PROJECT","reason":"考察实现"}
            """;

    /**
     * 追问轮次的题面：必须与首题不同。
     * 第二组追问治理的重复门禁（R3）会拒绝与历史问题重复的题目，
     * 夹具不能靠"同一段文字反复出题"来构造多轮对话。
     */
    private static final String FOLLOW_UP_QUESTION_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"L4","question":"请结合最近的项目说明 %s 在线上出现过的性能问题，以及你如何定位并解决","questionType":"DEPTH","reason":"考察实战深度"}
            """;

    private static final String ANALYSIS_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"L2","answerSummary":"回答摘要","evidence":[],"evidenceSufficiency":"%s","strengths":[],"gaps":[],"suggestedNextAction":"%s","followUpDirection":"%s","nextSkill":null,"nextLevel":null}
            """;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    // ==================== 构造工具 ====================

    private void overrideJdAnalysis(String json) {
        JobDescriptionAnalysis analysis = new JobDescriptionAnalysis();
        analysis.setJobDescriptionVersionId(jdVersionId);
        analysis.setStatus(1);
        analysis.setAnalysisResult(json);
        analysis.setModelName("test-model");
        analysis.setCreateTime(LocalDateTime.now());
        analysis.setUpdateTime(LocalDateTime.now());
        jobDescriptionAnalysisMapper.insert(analysis);
    }

    private String jdJson(String... skillPairs) {
        StringBuilder skills = new StringBuilder();
        for (int i = 0; i < skillPairs.length; i += 2) {
            if (skills.length() > 0) {
                skills.append(',');
            }
            skills.append("{\"name\":\"").append(skillPairs[i])
                    .append("\",\"importance\":\"").append(skillPairs[i + 1]).append("\"}");
        }
        return """
                {"position":"Java后端开发工程师","positionLevel":"中级",
                 "skills":[%s],
                 "requirements":["3年以上Java开发经验"],"testDirections":["Java并发"]}
                """.formatted(skills);
    }

    private String question(String skill) {
        return QUESTION_TEMPLATE.formatted(skill, "L3", skill);
    }

    private String followUpQuestion(String skill) {
        return FOLLOW_UP_QUESTION_TEMPLATE.formatted(skill, skill);
    }

    private String analysis(String skill, String sufficiency, String nextAction) {
        return analysis(skill, sufficiency, nextAction, "继续追问");
    }

    private String analysis(String skill, String sufficiency, String nextAction, String followUpDirection) {
        return ANALYSIS_TEMPLATE.formatted(skill, sufficiency, nextAction, followUpDirection);
    }

    /**
     * 组装一份单题 confidence 可指定的评分响应（用于验证"后端不改写置信度"）。
     */
    private String evaluationJson(List<Long> messageIds, BigDecimal score, BigDecimal confidence) throws Exception {
        List<Map<String, Object>> answerScores = new ArrayList<>();
        for (Long id : messageIds) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", id);
            item.put("score", score);
            item.put("confidence", confidence);
            item.put("reasoning", "证据不足，仅给出基础分");
            item.put("strengths", List.of());
            item.put("weaknesses", List.of("缺少细节"));
            item.put("evidence", List.of());
            answerScores.add(item);
        }
        String[] dimKeys = {"technicalDepth", "problemSolving", "projectAuthenticity", "communication", "jdFit"};
        Map<String, Object> dims = new LinkedHashMap<>();
        for (String key : dimKeys) {
            Map<String, Object> dim = new LinkedHashMap<>();
            dim.put("score", new BigDecimal("6.0"));
            dim.put("explanation", "维度说明");
            dims.put(key, dim);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("answerScores", answerScores);
        root.put("dimensionScores", dims);
        root.put("projectVerifiability", "VERIFIABLE");
        root.put("skillPerformance", List.of());
        Map<String, Object> jdMatch = new LinkedHashMap<>();
        jdMatch.put("score", new BigDecimal("6.0"));
        jdMatch.put("comment", "匹配");
        root.put("jdMatch", jdMatch);
        root.put("overallComment", "总体评价");
        root.put("strengths", List.of("基础尚可"));
        root.put("weaknesses", List.of("深度不足"));
        root.put("suggestions", List.of("加强练习"));
        return jsonMapper.writeValueAsString(root);
    }

    private void generateReport(String sessionId) throws Exception {
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(2));
    }

    // ==================== T-27：手动结束但 high 未全覆盖 ====================

    @Test
    @DisplayName("T-27 手动结束且 high 未全覆盖：报告 complete=false 并列出未覆盖技能")
    void t27_manualEndWithUncoveredHighSkills_reportMarksIncomplete() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高", "Spring Boot", "高", "MySQL", "中"));
        fakeChatModel.enqueueResponses(
                question("Java"), analysis("Java", "PARTIAL", "FOLLOW_UP"),
                // 第二轮题面与追问方向都必须与第一轮不同：重复题面 / 重复方向会被第二组治理拦截
                followUpQuestion("Java"), analysis("Java", "PARTIAL", "FOLLOW_UP", "追问线上故障的定位过程"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第二轮回答"));
        // 手动结束：此时只覆盖 Java，Spring Boot 从未形成有效三元组
        endSession(sessionId);

        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("7.0"), new BigDecimal("7.0")),
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
                        new BigDecimal("6.0"), new BigDecimal("6.0"))));
        generateReport(sessionId);

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coverage.complete").value(false))
                .andExpect(jsonPath("$.data.coverage.requiredHighSkills.length()").value(2))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills.length()").value(1))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills[0]").value("Java"))
                .andExpect(jsonPath("$.data.coverage.uncoveredHighSkills.length()").value(1))
                .andExpect(jsonPath("$.data.coverage.uncoveredHighSkills[0]").value("Spring Boot"))
                .andExpect(jsonPath("$.data.coverage.validAnswerCount").value(2));
    }

    // ==================== T-34：INSUFFICIENT 计入覆盖 ====================

    @Test
    @DisplayName("T-34 INSUFFICIENT 覆盖最后一个 high 技能：计入覆盖、结束、报告 complete=true")
    void t34_insufficientAnswerCountsAsCoverage() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高", "MySQL", "高"));
        fakeChatModel.enqueueResponses(
                question("Java"), analysis("Java", "INSUFFICIENT", "FOLLOW_UP"),
                QUESTION_JAVA_L4, ANALYSIS_SWITCH_MYSQL,
                question("MySQL"), analysis("MySQL", "INSUFFICIENT", "FOLLOW_UP"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "不太清楚 Java 并发。"));
        nextQuestion(sessionId);
        assertEquals("SWITCH", submitAnswer(sessionId, "慢查询先定位 SQL 再 explain。"));
        nextQuestion(sessionId);
        assertEquals("END", submitAnswer(sessionId, "MySQL 索引只知道一点。"),
                "INSUFFICIENT 的回答同样计入覆盖，覆盖完成 + 3 次有效回答即结束");

        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("4.0"), new BigDecimal("5.0"), new BigDecimal("4.0")),
                List.of(new BigDecimal("5.0"), new BigDecimal("5.0"), new BigDecimal("5.0"),
                        new BigDecimal("5.0"), new BigDecimal("5.0"))));
        generateReport(sessionId);

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coverage.complete").value(true))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills.length()").value(2))
                .andExpect(jsonPath("$.data.coverage.uncoveredHighSkills.length()").value(0))
                .andExpect(jsonPath("$.data.coverage.validAnswerCount").value(3));
    }

    // ==================== T-42：手动结束与覆盖完成同时发生 ====================

    @Test
    @DisplayName("T-42 手动结束时覆盖已完整：最终 END，报告 complete 与实际覆盖一致")
    void t42_manualEndWhenCoverageComplete_reportMatchesActualCoverage() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高", "MySQL", "中"));
        fakeChatModel.enqueueResponses(
                question("Java"), analysis("Java", "SUFFICIENT", "FOLLOW_UP"),
                // 第二轮题面与追问方向都必须与第一轮不同：重复题面 / 重复方向会被第二组治理拦截
                followUpQuestion("Java"), analysis("Java", "SUFFICIENT", "FOLLOW_UP", "追问线上故障的定位过程"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第二轮回答"),
                "只有 2 次有效回答，即使 high 已覆盖也不得自动结束");

        endSession(sessionId);

        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("8.0"), new BigDecimal("8.0")),
                List.of(new BigDecimal("7.0"), new BigDecimal("7.0"), new BigDecimal("7.0"),
                        new BigDecimal("7.0"), new BigDecimal("7.0"))));
        generateReport(sessionId);

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coverage.complete").value(true))
                .andExpect(jsonPath("$.data.coverage.requiredHighSkills.length()").value(1))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills[0]").value("Java"))
                .andExpect(jsonPath("$.data.coverage.validAnswerCount").value(2));
    }

    // ==================== T-35b：后端不改写 confidence ====================

    @Test
    @DisplayName("T-35b INSUFFICIENT 场景的 confidence 原样落库（HALF_UP 三位小数），不提升不改分")
    void t35b_confidenceStoredAsIsWithThreeDecimals() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高"));
        fakeChatModel.enqueueResponses(question("Java"), analysis("Java", "INSUFFICIENT", "FOLLOW_UP"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "只记得一点概念。"));
        endSession(sessionId);

        List<Long> ids = analysisMessageIds(sessionId);
        // 0.2345 → HALF_UP 三位小数 = 0.235；后端既不提升也不改写
        fakeChatModel.enqueueResponses(
                evaluationJson(ids, new BigDecimal("4.0"), new BigDecimal("0.2345")));
        generateReport(sessionId);

        List<AnswerScore> scores = answerScoreMapper.selectList(
                new LambdaQueryWrapper<AnswerScore>().eq(AnswerScore::getSessionId, Long.valueOf(sessionId)));
        assertEquals(1, scores.size());
        assertEquals(0, new BigDecimal("0.235").compareTo(scores.get(0).getConfidence()),
                "置信度必须按 HALF_UP 保留三位小数，实际=" + scores.get(0).getConfidence());
        assertEquals(0, new BigDecimal("4.0").compareTo(scores.get(0).getScore()),
                "证据不足不得改变单题分（后端不因 confidence 低而扣分或提分）");

        // 报告里的覆盖仍然完整：覆盖是"考察覆盖"，与证据是否充分无关
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coverage.complete").value(true))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills").value(hasItem("Java")));
    }

    // ==================== 历史报告兼容：coverage 为 null ====================

    @Test
    @DisplayName("历史报告（无 coverage_summary）返回 coverage=null，不得伪装成覆盖完整")
    void legacyReportWithoutCoverageSummary_returnsNullCoverage() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高"));
        fakeChatModel.enqueueResponses(question("Java"), analysis("Java", "SUFFICIENT", "FOLLOW_UP"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "回答"));
        endSession(sessionId);

        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationResponse(ids,
                List.of(new BigDecimal("7.0")),
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
                        new BigDecimal("6.0"), new BigDecimal("6.0"))));
        generateReport(sessionId);

        // 模拟历史报告：清空覆盖摘要列
        jdbcTemplate.update("UPDATE session_summary SET coverage_summary = NULL WHERE session_id = ?",
                Long.valueOf(sessionId));

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coverage").isEmpty());
    }

}
