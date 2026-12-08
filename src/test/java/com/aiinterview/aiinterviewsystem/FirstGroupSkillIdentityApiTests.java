package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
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

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 审计 T-08：技能身份在<b>五处落点</b>的一致性验收。
 *
 * <p>本类只锁定一件事：同一个技能从"JD 原始名"出发，经过 QUESTION → ANALYSIS → answer_score →
 * session_summary → coverage（含报告接口输出）后，身份判定规则必须完全一致，不允许出现
 * "同一技能在报告里分裂成两条"或"题目与分析记到不同技能名下"的情况。
 *
 * <p>三条独立断言链：
 * <ol>
 *   <li><b>T-08a</b>：AI 在分析与技能表现里返回大小写/空白变体（{@code " spring  boot "}、
 *       {@code "MYSQL"}）时，五处落点必须统一为 JD 展示名；且报告技能分必须能由 answer_score
 *       实际记录复算（技能分只来自评分表）。</li>
 *   <li><b>T-08b</b>：QUESTION 与 ANALYSIS 技能身份<b>不一致</b>时整轮作废（零写入、可重试），
 *       该技能<b>不得</b>因此增加覆盖。</li>
 *   <li><b>T-08c</b>：覆盖判定不依赖 answer_score——结束判定时评分表尚无任何记录，
 *       报告落库后 answer_score 条数恰好等于有效三元组数、技能集合等于覆盖技能集合。</li>
 * </ol>
 *
 * <p>口径说明：覆盖只统计 JD 中 importance=高 的技能，且必须来自有效
 * {@code QUESTION → ANSWER → ANALYSIS} 三元组；INSUFFICIENT 计入覆盖但不代表掌握。
 */
class FirstGroupSkillIdentityApiTests extends BaseFlowTest {

    private static final String QUESTION_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"%s","question":"请介绍 %s 的实现细节","questionType":"PROJECT","reason":"考察目标技能"}
            """;

    /**
     * 追问轮次的题面：必须与首题不同。
     * 第二组追问治理的重复门禁（R3）会拒绝与历史问题重复的题目，
     * 夹具不能靠"同一段文字反复出题"来构造多轮对话。
     */
    private static final String FOLLOW_UP_QUESTION_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"L4","question":"请结合最近的项目说明 %s 在线上出现过的性能问题，以及你如何定位并解决","questionType":"DEPTH","reason":"考察目标技能的实战深度"}
            """;

    private static final String ANALYSIS_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"L2","answerSummary":"回答摘要","evidence":[],"evidenceSufficiency":"%s","strengths":[],"gaps":[],"suggestedNextAction":"%s","followUpDirection":"继续追问","nextSkill":%s,"nextLevel":%s}
            """;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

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
        return analysis(skill, sufficiency, nextAction, null, null);
    }

    private String analysis(String skill, String sufficiency, String nextAction,
                            String nextSkill, String nextLevel) {
        return ANALYSIS_TEMPLATE.formatted(skill, sufficiency, nextAction,
                nextSkill == null ? "null" : "\"" + nextSkill + "\"",
                nextLevel == null ? "null" : "\"" + nextLevel + "\"");
    }

    /**
     * 组装综合评分响应，skillPerformance 使用调用方给出的（可能是变体写法的）技能名。
     */
    private String evaluationJson(List<Long> messageIds, List<BigDecimal> scores,
                                  List<String> skillPerformanceNames) throws Exception {
        List<Map<String, Object>> answerScores = new ArrayList<>();
        for (int i = 0; i < messageIds.size(); i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", messageIds.get(i));
            item.put("score", scores.get(i));
            item.put("confidence", new BigDecimal("0.8"));
            item.put("reasoning", "根据回答中的证据评分");
            item.put("strengths", List.of("表达清晰"));
            item.put("weaknesses", List.of("细节不足"));
            item.put("evidence", List.of("回答证据点"));
            answerScores.add(item);
        }
        List<Map<String, Object>> skillPerformance = new ArrayList<>();
        for (String name : skillPerformanceNames) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("skill", name);
            // AI 给出的参考分不参与落库（后端按单题分聚合），故意给一个明显不同的值
            item.put("score", new BigDecimal("1.0"));
            item.put("comment", "AI 评语：" + name);
            skillPerformance.add(item);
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
        root.put("skillPerformance", skillPerformance);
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

    // ==================== 查询工具 ====================

    private List<InterviewMessage> messages(String sessionId) {
        return interviewMessageMapper.selectList(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .orderByAsc(InterviewMessage::getId));
    }

    private List<String> skillsOfType(String sessionId, String messageType) {
        return messages(sessionId).stream()
                .filter(m -> messageType.equals(m.getMessageType()))
                .map(InterviewMessage::getSkill)
                .toList();
    }

    private List<AnswerScore> answerScores(String sessionId) {
        return answerScoreMapper.selectList(
                new LambdaQueryWrapper<AnswerScore>()
                        .eq(AnswerScore::getSessionId, Long.valueOf(sessionId))
                        .orderByAsc(AnswerScore::getId));
    }

    private SessionSummary summary(String sessionId) {
        return sessionSummaryMapper.selectOne(
                new LambdaQueryWrapper<SessionSummary>()
                        .eq(SessionSummary::getSessionId, Long.valueOf(sessionId)));
    }

    private String sessionStatus(String sessionId) {
        return interviewSessionMapper.selectById(Long.valueOf(sessionId)).getStatus();
    }

    // ==================== T-08a：五处落点身份一致 ====================

    @Test
    @DisplayName("T-08a 技能变体写法在 QUESTION/ANALYSIS/answer_score/session_summary/coverage 五处统一为 JD 展示名")
    void t08a_skillIdentityConsistentAcrossAllFiveStores() throws Exception {
        // 首题技能由 selectInitialSkill 决定：优先选简历已覆盖的技能（基类简历覆盖 Java/MySQL），
        // 因此把 MySQL 放在 JD 首位，让"首题技能"可预测。
        overrideJdAnalysis(jdJson("MySQL", "高", "Spring Boot", "高"));
        fakeChatModel.enqueueResponses(
                // 第 1 轮：分析侧用小写
                question("MySQL"), analysis("mysql", "SUFFICIENT", "FOLLOW_UP"),
                // 第 2 轮：分析侧用全大写（题面必须与第 1 轮不同，重复题面会被第二组治理拦截）
                followUpQuestion("MySQL"), analysis("MYSQL", "SUFFICIENT", "SWITCH", "Spring Boot", "L2"),
                // 第 3 轮：分析侧用小写 + 前后空白 + 双空格
                question("Spring Boot"), analysis(" spring  boot ", "SUFFICIENT", "FOLLOW_UP"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);
        assertEquals("SWITCH", submitAnswer(sessionId, "第二轮回答"));
        nextQuestion(sessionId);
        assertEquals("END", submitAnswer(sessionId, "第三轮回答"),
                "3 次有效回答 + high 技能全覆盖 → 规则优先结束");

        // ---- 落点 1/2：QUESTION 与 ANALYSIS 的技能名必须逐条完全一致 ----
        List<String> questionSkills = skillsOfType(sessionId, "QUESTION");
        List<String> analysisSkills = skillsOfType(sessionId, "ANALYSIS");
        assertEquals(List.of("MySQL", "MySQL", "Spring Boot"), questionSkills,
                "题目技能必须是 JD 原始展示名");
        assertEquals(questionSkills, analysisSkills,
                "ANALYSIS 必须与 QUESTION 使用同一展示名（大小写/空白变体不得落库）");

        // ---- 覆盖判定先于评分：此刻评分表必须为空 ----
        assertEquals(0L, answerScoreMapper.selectCount(
                        new LambdaQueryWrapper<AnswerScore>()
                                .eq(AnswerScore::getSessionId, Long.valueOf(sessionId))),
                "结束判定时 answer_score 尚不存在，覆盖不可能依赖它");

        List<Long> analysisIds = analysisMessageIds(sessionId);
        assertEquals(3, analysisIds.size());
        fakeChatModel.enqueueResponses(evaluationJson(analysisIds,
                List.of(new BigDecimal("7.0"), new BigDecimal("8.0"), new BigDecimal("6.0")),
                // AI 故意返回变体写法，后端必须归一为展示名而不是新增技能条目
                List.of("MYSQL", "spring boot")));
        generateReport(sessionId);

        // ---- 落点 3：answer_score 的技能名与三元组一致 ----
        List<AnswerScore> scores = answerScores(sessionId);
        assertEquals(3, scores.size(), "单题评分条数必须等于有效三元组数");
        assertEquals(List.of("MySQL", "MySQL", "Spring Boot"),
                scores.stream().map(AnswerScore::getSkill).toList(),
                "answer_score.skill 必须与 ANALYSIS 技能同名");
        assertEquals(analysisIds, scores.stream().map(AnswerScore::getMessageId).toList(),
                "answer_score.message_id 必须逐条对应 ANALYSIS 消息");

        // ---- 落点 4：session_summary.coverage_summary ----
        SessionSummary summary = summary(sessionId);
        assertNotNull(summary, "报告落库后必须存在会话摘要");
        assertNotNull(summary.getCoverageSummary(), "报告必须记录技能覆盖摘要");
        var coverageNode = jsonMapper.readTree(summary.getCoverageSummary());
        assertEquals(2, coverageNode.get("requiredHighSkills").size());
        assertEquals("MySQL", coverageNode.get("requiredHighSkills").get(0).asText());
        assertEquals("Spring Boot", coverageNode.get("requiredHighSkills").get(1).asText());
        assertEquals(2, coverageNode.get("coveredHighSkills").size(),
                "两个 high 技能都必须被有效三元组覆盖");
        assertEquals(0, coverageNode.get("uncoveredHighSkills").size());
        assertEquals(2, coverageNode.get("coveredSkills").size(),
                "覆盖技能集合不得因变体写法分裂");
        assertEquals(3, coverageNode.get("validAnswerCount").asInt());
        assertTrue(coverageNode.get("complete").asBoolean());

        // 摘要里的技能表现 JSON 同样只能是展示名
        var skillPerfNode = jsonMapper.readTree(summary.getSkillPerformance());
        assertEquals(2, skillPerfNode.size(), "同一技能的变体不得产生重复条目");
        assertEquals("MySQL", skillPerfNode.get(0).get("skill").asText());
        assertEquals("Spring Boot", skillPerfNode.get(1).get("skill").asText());

        // ---- 落点 5：报告接口输出（coverage + 技能分） ----
        String body = mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coverage.complete").value(true))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills.length()").value(2))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills[0]").value("MySQL"))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills[1]").value("Spring Boot"))
                .andExpect(jsonPath("$.data.coverage.validAnswerCount").value(3))
                .andExpect(jsonPath("$.data.coverage.coveredSkills.length()").value(2))
                .andReturn().getResponse().getContentAsString();

        var reportSkillPerf = jsonMapper.readTree(body).get("data").get("skillPerformance");
        assertEquals(2, reportSkillPerf.size(), "报告技能表现条数必须等于本场技能数");
        assertEquals("MySQL", reportSkillPerf.get(0).get("skill").asText());
        assertEquals("Spring Boot", reportSkillPerf.get(1).get("skill").asText());

        // 技能分必须由 answer_score 复算：(7.0 + 8.0) / 2 = 7.5，Spring Boot = 6.0；
        // AI 在 skillPerformance 里给的参考分 1.0 一律不采用
        assertEquals(0, new BigDecimal("7.5")
                        .compareTo(new BigDecimal(reportSkillPerf.get(0).get("score").asText())),
                "MySQL 技能分必须是两条单题分的算术平均，而不是 AI 给的参考分");
        assertEquals(0, new BigDecimal("6.0")
                        .compareTo(new BigDecimal(reportSkillPerf.get(1).get("score").asText())),
                "Spring Boot 技能分必须等于其单题分");
    }

    // ==================== T-08b：身份不一致不得增加覆盖 ====================

    @Test
    @DisplayName("T-08b QUESTION 与 ANALYSIS 技能身份不一致：整轮作废零写入，且不得增加覆盖")
    void t08b_questionAnalysisSkillMismatch_doesNotIncreaseCoverage() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高", "MySQL", "高"));
        fakeChatModel.enqueueResponses(question("Java"));

        String sessionId = createSession();
        startSession(sessionId);
        long messagesBefore = messages(sessionId).size();

        // 题目问 Java，分析却记到 MySQL 名下：必须整轮作废
        fakeChatModel.enqueueResponses(analysis("MySQL", "SUFFICIENT", "FOLLOW_UP"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "回答内容"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("不一致")));

        assertEquals(messagesBefore, messages(sessionId).size(),
                "技能身份不一致必须零写入（不落 ANSWER、不落 ANALYSIS）");
        assertEquals("WAIT_ANSWER", sessionStatus(sessionId), "失败不得推进状态机");

        // 同一题用正确技能重试：应当正常计入一次有效回答
        fakeChatModel.enqueueResponses(analysis("Java", "SUFFICIENT", "FOLLOW_UP"));
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "回答内容"));

        endSession(sessionId);
        List<Long> ids = analysisMessageIds(sessionId);
        assertEquals(1, ids.size(), "被拒绝的那一轮不得留下 ANALYSIS 记录");
        fakeChatModel.enqueueResponses(evaluationJson(ids,
                List.of(new BigDecimal("7.0")), List.of("Java")));
        generateReport(sessionId);

        // MySQL 从未被真正考察：不得因为那次错配的分析结果而被算作已覆盖
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coverage.complete").value(false))
                .andExpect(jsonPath("$.data.coverage.validAnswerCount").value(1))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills.length()").value(1))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills[0]").value("Java"))
                .andExpect(jsonPath("$.data.coverage.uncoveredHighSkills.length()").value(1))
                .andExpect(jsonPath("$.data.coverage.uncoveredHighSkills[0]").value("MySQL"));

        List<AnswerScore> scores = answerScores(sessionId);
        assertEquals(1, scores.size());
        assertEquals("Java", scores.get(0).getSkill(),
                "评分记录只能落在真实考察的技能上");
    }

    // ==================== T-08c：answer_score 只用于评分统计 ====================

    @Test
    @DisplayName("T-08c answer_score 只用于评分统计：报告落库后条数等于有效三元组数，删除后覆盖结论不变")
    void t08c_answerScoreOnlyFeedsScoringNotCoverage() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高", "MySQL", "高"));
        fakeChatModel.enqueueResponses(
                question("Java"), analysis("Java", "INSUFFICIENT", "FOLLOW_UP"),
                // 第 2 轮仍是 Java 追问：题面必须与第 1 轮不同（重复题面会被第二组治理拦截）
                followUpQuestion("Java"), analysis("Java", "SUFFICIENT", "SWITCH", "MySQL", "L2"),
                question("MySQL"), analysis("MySQL", "SUFFICIENT", "FOLLOW_UP"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);
        assertEquals("SWITCH", submitAnswer(sessionId, "第二轮回答"));
        nextQuestion(sessionId);
        assertEquals("END", submitAnswer(sessionId, "第三轮回答"),
                "INSUFFICIENT 的回答同样计入覆盖，覆盖完成即结束");

        List<Long> analysisIds = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationJson(analysisIds,
                List.of(new BigDecimal("4.0"), new BigDecimal("8.0"), new BigDecimal("6.0")),
                List.of("Java", "MySQL")));
        generateReport(sessionId);

        List<AnswerScore> scores = answerScores(sessionId);
        SessionSummary summary = summary(sessionId);
        var coverageNode = jsonMapper.readTree(summary.getCoverageSummary());

        // 评分表条数 == 有效三元组数 == 覆盖摘要里的有效回答次数
        assertEquals(3, scores.size());
        assertEquals(3, coverageNode.get("validAnswerCount").asInt());
        assertEquals(analysisIds, scores.stream().map(AnswerScore::getMessageId).toList());

        // 评分记录的技能集合 == 覆盖技能集合（同一身份，不多不少）
        List<String> scoreSkills = scores.stream().map(AnswerScore::getSkill).distinct().toList();
        List<String> coveredSkills = new ArrayList<>();
        coverageNode.get("coveredSkills").forEach(node -> coveredSkills.add(node.asText()));
        assertEquals(coveredSkills, scoreSkills,
                "评分记录与覆盖摘要的技能集合必须一致");

        // 覆盖结论与评分表解耦：清空评分记录后覆盖仍完整（覆盖来自消息三元组，不是评分表）
        answerScoreMapper.delete(new LambdaQueryWrapper<AnswerScore>()
                .eq(AnswerScore::getSessionId, Long.valueOf(sessionId)));
        assertEquals(0L, answerScoreMapper.selectCount(
                new LambdaQueryWrapper<AnswerScore>()
                        .eq(AnswerScore::getSessionId, Long.valueOf(sessionId))));

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coverage.complete").value(true))
                .andExpect(jsonPath("$.data.coverage.validAnswerCount").value(3))
                .andExpect(jsonPath("$.data.coverage.coveredHighSkills.length()").value(2));

        // 反向：覆盖完整不等于都掌握——首轮是 INSUFFICIENT，Java 技能分仍被如实拉低
        var reportSkillPerf = jsonMapper.readTree(
                mockMvc.perform(authorized(get("/interview-sessions/" + sessionId + "/report")))
                        .andReturn().getResponse().getContentAsString())
                .get("data").get("skillPerformance");
        assertFalse(reportSkillPerf.isEmpty());
        assertEquals("Java", reportSkillPerf.get(0).get("skill").asText());
        assertEquals(0, new BigDecimal("6.0")
                        .compareTo(new BigDecimal(reportSkillPerf.get(0).get("score").asText())),
                "Java 技能分是 (4.0 + 8.0) / 2 = 6.0：覆盖完整不代表证据充分");
    }

}
