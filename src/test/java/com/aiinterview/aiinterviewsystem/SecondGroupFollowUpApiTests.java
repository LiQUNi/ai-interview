package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpGovernor;
import com.aiinterview.aiinterviewsystem.service.interview.followup.QuestionHistory;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第二组 F-01 追问治理端到端验收（E 层：真实 HTTP + 真实消息表 + 脚本化 AI）。
 *
 * <p>验证的是"后端治理真的生效"，而不是"代码能跑"：
 * <ul>
 *   <li>连续追问上限：同一技能最多 3 道题，第 4 道必须切换到其他技能，且不得结束面试；</li>
 *   <li>累计追问上限：切换离开再回来也不重置；</li>
 *   <li>问题重复：确定性重复必须重新生成，两次都重复则换候选技能；</li>
 *   <li>计数口径：AI 失败 / 重复提交不产生 QUESTION、不增加任何计数。</li>
 * </ul>
 */
class SecondGroupFollowUpApiTests extends BaseFlowTest {

    private static final String QUESTION_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"L3","question":"请介绍 %s 的实现细节 %d","questionType":"PROJECT","reason":"考察实现"}
            """;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private FollowUpGovernor followUpGovernor;

    // ==================== 构造工具 ====================

    private String analysisJson(String skill, String action, String direction) {
        return analysisJson(skill, action, direction, null, null);
    }

    private String analysisJson(String skill, String action, String direction,
                                String nextSkill, String nextLevel) {
        return """
                {"currentSkill":"%s","capabilityLevel":"L2","answerSummary":"回答摘要","evidence":[],"evidenceSufficiency":"INSUFFICIENT","strengths":[],"gaps":["缺口"],"suggestedNextAction":"%s","followUpDirection":%s,"nextSkill":%s,"nextLevel":%s}
                """.formatted(skill, action,
                direction == null ? "null" : "\"" + direction + "\"",
                nextSkill == null ? "null" : "\"" + nextSkill + "\"",
                nextLevel == null ? "null" : "\"" + nextLevel + "\"");
    }

    /**
     * 读取某道 QUESTION 落库的 producedBy（持久化事实，不是内存对象）。
     */
    private String producedBy(InterviewMessage question) {
        try {
            return jsonMapper.readTree(question.getStructuredData()).path("producedBy").asText("");
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 从已持久化消息重建历史（与生产同一入口，用于断言方向是否被消耗）。
     */
    private QuestionHistory historyOf(String sessionId) {
        List<InterviewMessage> messages = interviewMessageMapper.selectList(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .orderByAsc(InterviewMessage::getId));
        return followUpGovernor.historyOf(messages);
    }

    private String questionJson(String skill, String text) {
        return """
                {"currentSkill":"%s","capabilityLevel":"L3","question":"%s","questionType":"PROJECT","reason":"考察实现"}
                """.formatted(skill, text);
    }

    private void overrideJdAnalysis(String... skillPairs) {
        StringBuilder skills = new StringBuilder();
        for (int i = 0; i < skillPairs.length; i += 2) {
            if (skills.length() > 0) {
                skills.append(',');
            }
            skills.append("{\"name\":\"").append(skillPairs[i])
                    .append("\",\"importance\":\"").append(skillPairs[i + 1]).append("\"}");
        }
        String json = """
                {"position":"Java后端开发工程师","positionLevel":"中级",
                 "skills":[%s],
                 "requirements":["3年以上Java开发经验","熟悉 MySQL 索引优化"],"testDirections":["Java并发"]}
                """.formatted(skills);
        JobDescriptionAnalysis analysis = new JobDescriptionAnalysis();
        analysis.setJobDescriptionVersionId(jdVersionId);
        analysis.setStatus(1);
        analysis.setAnalysisResult(json);
        analysis.setModelName("test-model");
        analysis.setCreateTime(LocalDateTime.now());
        analysis.setUpdateTime(LocalDateTime.now());
        jobDescriptionAnalysisMapper.insert(analysis);
    }

    private void insertMessage(Long sessionId, String type, String skill, String content, String structuredData) {
        InterviewMessage message = new InterviewMessage();
        message.setSessionId(sessionId);
        message.setRole("ANSWER".equals(type) ? "USER" : "AI");
        message.setMessageType(type);
        message.setSkill(skill);
        message.setLevel("L3");
        message.setContent(content);
        message.setStructuredData(structuredData);
        message.setCreateTime(LocalDateTime.now());
        interviewMessageMapper.insert(message);
    }

    /**
     * 直接构造 n 轮完整三元组（用于构造"已经追问了很多次"的历史状态）。
     */
    private void insertRounds(Long sessionId, int rounds, String skill, int startIndex) {
        for (int i = 0; i < rounds; i++) {
            insertMessage(sessionId, "QUESTION", skill, "请介绍 " + skill + " 的实现细节 " + (startIndex + i),
                    QUESTION_TEMPLATE.formatted(skill, skill, startIndex + i));
            insertMessage(sessionId, "ANSWER", null, "历史回答 " + (startIndex + i), null);
            insertMessage(sessionId, "ANALYSIS", skill, "历史回答摘要",
                    analysisJson(skill, "FOLLOW_UP", "历史方向 " + (startIndex + i)));
        }
    }

    private long countMessages(String sessionId, String type) {
        return interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .eq(InterviewMessage::getMessageType, type));
    }

    private List<InterviewMessage> questions(String sessionId) {
        return interviewMessageMapper.selectList(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .eq(InterviewMessage::getMessageType, "QUESTION")
                        .orderByAsc(InterviewMessage::getId));
    }

    // ==================== SG-F01-01：连续追问上限 ====================

    @Test
    void sgF01_01_consecutiveFollowUpLimitForcesSwitchInsteadOfEnd() throws Exception {
        overrideJdAnalysis("Java", "高", "MySQL", "高", "Redis", "低");
        fakeChatModel.enqueueResponses(
                QUESTION_JAVA_L3, analysisJson("Java", "FOLLOW_UP", "追问并发问题的处理"),
                QUESTION_JAVA_L4, analysisJson("Java", "FOLLOW_UP", "追问慢查询定位思路"),
                questionJson("Java", "Java 线程池的核心参数与拒绝策略如何选择？"),
                analysisJson("Java", "FOLLOW_UP", "追问线程池参数取舍"),
                QUESTION_MYSQL_L2);

        String sessionId = createSession();
        startSession(sessionId);

        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第二轮回答"), "第 2 道题后仍允许追问");
        nextQuestion(sessionId);

        // 第 3 道 Java 题之后：连续追问已达上限（3 道），必须切换技能而不是继续追问，更不能结束
        String status3 = submitAnswer(sessionId, "第三轮回答");
        assertEquals("SWITCH", status3, "连续 3 道后必须切换到其他技能");
        assertNotEquals("END", status3, "追问额度耗尽不得结束面试");

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SWITCH"))
                .andExpect(jsonPath("$.data.currentSkill").value("MySQL"));

        nextQuestion(sessionId);
        List<InterviewMessage> questions = questions(sessionId);
        assertEquals(4, questions.size());
        assertEquals("MySQL", questions.get(3).getSkill(), "第 4 道题必须换到未覆盖的高重要度技能");
        assertTrue(questions.get(3).getContent().contains("MySQL"), "题面必须真的围绕新技能");
    }

    // ==================== SG-F01-03：累计追问上限（切换离开再切回） ====================

    @Test
    void sgF01_03_cumulativeFollowUpLimitSurvivesSkillSwitch() throws Exception {
        // 真实动作序列：Java 初始 + 追问 + 追问（2 次）→ MySQL 切换 → Java 切回（SWITCH，不计追问）
        // → Java 追问（第 3 次，计满）→ 待回答的这道题是第 3 次追问，回答后必须切换技能
        overrideJdAnalysis("Java", "高", "MySQL", "高", "Redis", "高");
        String sessionId = createSession();
        Long id = Long.valueOf(sessionId);
        assertEquals(1, interviewSessionMapper.updateStatusIfCurrent(
                id, "INIT", "WAIT_ANSWER", "Java", LocalDateTime.now(), null));
        insertRounds(id, 3, "Java", 0);
        insertRounds(id, 1, "MySQL", 0);
        insertRounds(id, 1, "Java", 100);          // 切回 Java：SWITCH，不是追问
        insertMessage(id, "QUESTION", "Java", "请介绍 Java 的实现细节（待回答）",
                QUESTION_TEMPLATE.formatted("Java", "Java", 999));

        QuestionHistory beforeAnswer = historyOf(sessionId);
        assertEquals(3, beforeAnswer.confirmedFollowUpCount("java"),
                "Java 实际追问 3 次：第 2、3 道 + 待回答这道；切回那道不算");
        assertEquals(0, beforeAnswer.unknownFollowUpCount("java"));

        fakeChatModel.respondWith(analysisJson("Java", "FOLLOW_UP", "又一个新方向"));

        String status = submitAnswer(sessionId, "第四道 Java 题的回答");

        assertEquals("SWITCH", status, "累计追问已达 3 次，必须切换技能");
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(jsonPath("$.data.currentSkill").value("Redis"));
    }

    // ==================== SG-F01-04：问题重复检测 ====================

    @Test
    void sgF01_04_duplicateQuestionIsRegeneratedBeforePersisting() throws Exception {
        String duplicate = "请介绍你项目中的Java并发实践";
        fakeChatModel.enqueueResponses(
                questionJson("Java", duplicate),
                analysisJson("Java", "FOLLOW_UP", "追问并发细节"),
                // 第一次生成与历史问题完全相同 → 必须被拒绝并重新生成
                questionJson("Java", duplicate),
                QUESTION_JAVA_L4);

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));

        int generationCallsBefore = fakeChatModel.getGenerationCalls();
        nextQuestion(sessionId);

        List<InterviewMessage> questions = questions(sessionId);
        assertEquals(2, questions.size(), "重复问题不得落库");
        assertNotEquals(duplicate, questions.get(1).getContent(), "第二道题必须是重新生成的题目");
        assertEquals(2, fakeChatModel.getGenerationCalls() - generationCallsBefore,
                "重复后应重新生成一次（本轮共 2 次出题调用）");
    }

    @Test
    void sgF01_04_duplicateTwiceFallsBackToAnotherCandidateSkill() throws Exception {
        overrideJdAnalysis("Java", "高", "MySQL", "高", "Redis", "低");
        String duplicate = "请介绍你项目中的Java并发实践";
        fakeChatModel.enqueueResponses(
                questionJson("Java", duplicate),
                analysisJson("Java", "FOLLOW_UP", "追问并发细节"),
                // 同一技能连续两次生成都是重复 → 换候选技能
                questionJson("Java", duplicate),
                questionJson("Java", duplicate),
                QUESTION_MYSQL_L2);

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));

        int generationCallsBefore = fakeChatModel.getGenerationCalls();
        nextQuestion(sessionId);

        List<InterviewMessage> questions = questions(sessionId);
        assertEquals(2, questions.size());
        assertEquals("MySQL", questions.get(1).getSkill(),
                "同一技能两次重复后必须切换到下一个候选技能");
        assertTrue(questions.get(1).getContent().contains("MySQL"));
        assertEquals(3, fakeChatModel.getGenerationCalls() - generationCallsBefore,
                "重试次数必须有限（2 次 + 兜底 1 次）");
    }

    @Test
    void sgF01_04_duplicateQuestionNeverCountsAsAnsweredOrCovered() throws Exception {
        String duplicate = "请介绍你项目中的Java并发实践";
        fakeChatModel.enqueueResponses(
                questionJson("Java", duplicate),
                analysisJson("Java", "FOLLOW_UP", "追问并发细节"),
                questionJson("Java", duplicate),
                QUESTION_JAVA_L4);

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);

        assertEquals(1, countMessages(sessionId, "ANSWER"), "重复问题不得产生回答记录");
        assertEquals(1, countMessages(sessionId, "ANALYSIS"));
    }

    // ==================== SG-F01-08：失败与重复提交不计数 ====================

    @Test
    void sgF01_08_aiFailureDoesNotCreateQuestionOrAnswer() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);

        fakeChatModel.failWith(new RuntimeException("connection refused"));
        String body = jsonMapper.writeValueAsString(Map.of("content", "我的回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(0, countMessages(sessionId, "ANSWER"), "AI 失败不得产生回答记录");
        assertEquals(1, countMessages(sessionId, "QUESTION"), "AI 失败不得产生新问题");

        // 重试成功后仍然只有 1 道题、1 条回答 —— 失败请求不增加任何计数
        fakeChatModel.respondWith(analysisJson("Java", "FOLLOW_UP", "追问并发细节"));
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "重试的回答"));
        assertEquals(1, countMessages(sessionId, "ANSWER"));
        assertEquals(1, countMessages(sessionId, "QUESTION"));
    }

    @Test
    void sgF01_08_duplicateSubmitDoesNotAddQuestionHistory() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3, analysisJson("Java", "FOLLOW_UP", "追问并发细节"));
        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一次回答"));

        String body = jsonMapper.writeValueAsString(Map.of("content", "重复回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(1, countMessages(sessionId, "ANSWER"));
        assertEquals(1, countMessages(sessionId, "QUESTION"));
    }

    // ==================== T7 / T8：producedBy 持久化事实（真实业务链路） ====================

    @Test
    void t7_followUpQuestionPersistsProducedByAndConsumesDirection() throws Exception {
        fakeChatModel.enqueueResponses(
                questionJson("Java", "Java 线程池的核心参数有哪些？"),
                analysisJson("Java", "FOLLOW_UP", "追问线程池参数取舍"),
                questionJson("Java", "Java 线程池的队列容量如何估算？"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);

        List<InterviewMessage> questions = questions(sessionId);
        assertEquals(2, questions.size());
        assertEquals("INITIAL", producedBy(questions.get(0)), "首题必须是 INITIAL");
        assertEquals("FOLLOW_UP", producedBy(questions.get(1)), "同技能追问必须落库为 FOLLOW_UP");

        QuestionHistory history = historyOf(sessionId);
        assertEquals(1, history.confirmedFollowUpCount("java"));
        assertEquals(0, history.unknownFollowUpCount("java"));
        assertEquals(List.of("追问线程池参数取舍"), history.directionsOf("java"),
                "方向必须在 FOLLOW_UP 题目真正落库后才计入");
    }

    @Test
    void t8_threeActionsArePersistedWithProducedBy() throws Exception {
        overrideJdAnalysis("Java", "高", "MySQL", "高");
        fakeChatModel.enqueueResponses(
                questionJson("Java", "Java 线程池的核心参数有哪些？"),
                analysisJson("Java", "FOLLOW_UP", "追问线程池参数取舍"),
                questionJson("Java", "Java 线程池的队列容量如何估算？"),
                analysisJson("Java", "SWITCH", null, "MySQL", "L2"),
                questionJson("MySQL", "MySQL 索引失效的常见场景有哪些？"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);
        assertEquals("SWITCH", submitAnswer(sessionId, "第二轮回答"));
        nextQuestion(sessionId);

        List<InterviewMessage> questions = questions(sessionId);
        assertEquals(3, questions.size());
        assertEquals("INITIAL", producedBy(questions.get(0)));
        assertEquals("FOLLOW_UP", producedBy(questions.get(1)));
        assertEquals("SWITCH", producedBy(questions.get(2)), "切换后的首题必须落库为 SWITCH");
        assertEquals("MySQL", questions.get(2).getSkill());

        QuestionHistory history = historyOf(sessionId);
        assertEquals(1, history.confirmedFollowUpCount("java"));
        assertEquals(0, history.confirmedFollowUpCount("mysql"), "SWITCH 产生的问题不计入追问");
    }

    // ==================== T9：候选回退 → producedBy 必须是 SWITCH ====================

    @Test
    void t9_candidateFallbackPersistsSwitchNotFollowUp() throws Exception {
        overrideJdAnalysis("Java", "高", "MySQL", "高", "Redis", "低");
        String duplicate = "请介绍你项目中的Java并发实践";
        fakeChatModel.enqueueResponses(
                questionJson("Java", duplicate),
                analysisJson("Java", "FOLLOW_UP", "追问并发细节"),
                // 目标技能 Java 连续两次生成重复题 → 回退到候选技能 MySQL
                questionJson("Java", duplicate),
                questionJson("Java", duplicate),
                QUESTION_MYSQL_L2);

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));
        nextQuestion(sessionId);

        List<InterviewMessage> questions = questions(sessionId);
        assertEquals(2, questions.size());
        assertEquals("MySQL", questions.get(1).getSkill());
        assertEquals("SWITCH", producedBy(questions.get(1)),
                "决策为 FOLLOW_UP 但候选回退到别的技能时，对最终技能而言是 SWITCH");
        assertEquals(0, historyOf(sessionId).confirmedFollowUpCount("mysql"));
    }

    // ==================== T5 / T6：未落库的题目不得消耗方向 ====================

    @Test
    void t5_generationFailureDoesNotConsumeDirection() throws Exception {
        overrideJdAnalysis("Java", "高", "MySQL", "高");
        String duplicate = "请介绍你项目中的Java并发实践";
        fakeChatModel.enqueueResponses(
                questionJson("Java", duplicate),
                analysisJson("Java", "FOLLOW_UP", "追问并发细节"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一轮回答"));

        // 两个候选技能 × 两次生成全部重复 → 整轮失败，没有任何 QUESTION 落库
        fakeChatModel.enqueueResponses(
                questionJson("Java", duplicate), questionJson("Java", duplicate),
                questionJson("Java", duplicate), questionJson("Java", duplicate));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(1, countMessages(sessionId, "QUESTION"), "失败不得新增题目");
        QuestionHistory history = historyOf(sessionId);
        assertTrue(history.directionsOf("java").isEmpty(),
                "没有落库的追问题目，方向不得被消耗：" + history.directionsOf("java"));
        assertEquals(0, history.followUpCount("java"));
    }

    @Test
    void t6_rejectedAnalysisDoesNotConsumeDirection() throws Exception {
        // 分析返回了别的技能 → 整轮拒绝、零写入 → 方向不得被消耗
        fakeChatModel.enqueueResponses(
                questionJson("Java", "Java 线程池的核心参数有哪些？"),
                analysisJson("MySQL", "FOLLOW_UP", "追问索引失效场景"));

        String sessionId = createSession();
        startSession(sessionId);
        String body = jsonMapper.writeValueAsString(Map.of("content", "我的回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(0, countMessages(sessionId, "ANSWER"));
        assertEquals(0, countMessages(sessionId, "ANALYSIS"));
        QuestionHistory history = historyOf(sessionId);
        assertTrue(history.directionsOf("java").isEmpty());
        assertTrue(history.directionsOf("mysql").isEmpty());
    }

}
