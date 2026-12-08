package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第一组阶段 C 的端到端验收（E 层）：回答次数上限、覆盖驱动结束、重复提交与 INSUFFICIENT 语义。
 *
 * 与 {@code InterviewDecisionMakerTests}（C 层纯单元）互补：这里走真实 HTTP + 真实消息表，
 * 验证"计数来自有效三元组""第 20 次保存并结束""第 21 次在 AI 调用之前被拒绝"。
 *
 * 说明：T-23 / T-38 / T-43 按测试矩阵要求保持为三个独立用例，分别锁定
 * "第 21 次前置拒绝"、"第 20 次覆盖不完整仍保存并结束"、"第 20 次覆盖完整保存并结束 + 第 21 次拒绝"。
 */
class FirstGroupCoverageApiTests extends BaseFlowTest {

    private static final String QUESTION_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"L3","question":"请介绍 %s 的实现细节","questionType":"PROJECT","reason":"考察实现"}
            """;

    private static final String ANALYSIS_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"L2","answerSummary":"回答摘要","evidence":[],"evidenceSufficiency":"%s","strengths":[],"gaps":[],"suggestedNextAction":"%s","followUpDirection":"继续追问","nextSkill":null,"nextLevel":null}
            """;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    // ==================== 构造工具 ====================

    /**
     * 追加一条 JD 分析记录（覆盖式：读取时取 id 最大的一条）。
     */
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
     * 直接构造 n 轮完整三元组（用于构造"已经答了很多轮"的历史状态）。
     */
    private void insertRounds(Long sessionId, int rounds, String skill) {
        for (int i = 0; i < rounds; i++) {
            insertMessage(sessionId, "QUESTION", skill, "请介绍 " + skill + " 的实现细节 " + i,
                    QUESTION_TEMPLATE.formatted(skill, skill));
            insertMessage(sessionId, "ANSWER", null, "历史回答 " + i, null);
            insertMessage(sessionId, "ANALYSIS", skill, "历史回答摘要 " + i,
                    ANALYSIS_TEMPLATE.formatted(skill, "PARTIAL", "FOLLOW_UP"));
        }
    }

    /**
     * 构造一个"进行中"的会话：状态 WAIT_ANSWER，并挂一个待回答的问题。
     */
    private String prepareInProgressSession(String skill, int historyRounds) throws Exception {
        String sessionId = createSession();
        Long id = Long.valueOf(sessionId);
        int updated = interviewSessionMapper.updateStatusIfCurrent(
                id, "INIT", "WAIT_ANSWER", skill, LocalDateTime.now(), null);
        assertEquals(1, updated, "构造会话状态失败");
        insertRounds(id, historyRounds, skill);
        insertMessage(id, "QUESTION", skill, "请介绍 " + skill + " 的实现细节（待回答）",
                QUESTION_TEMPLATE.formatted(skill, skill));
        return sessionId;
    }

    private long answerCount(String sessionId) {
        return interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .eq(InterviewMessage::getMessageType, "ANSWER"));
    }

    private long analysisCount(String sessionId) {
        return interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .eq(InterviewMessage::getMessageType, "ANALYSIS"));
    }

    // ==================== T-23：第 21 次请求在 AI 调用之前被拒绝 ====================

    @Test
    void t23_twentyAnswersAlreadyPersisted_submitRejectedBeforeAiCallWithZeroWrites() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高", "MySQL", "中"));
        String sessionId = prepareInProgressSession("Java", 20);

        assertEquals(20, answerCount(sessionId), "前置状态应为 20 条回答");
        long messagesBefore = interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId)));

        fakeChatModel.respondWith(ANALYSIS_TEMPLATE.formatted("Java", "SUFFICIENT", "END"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "第 21 次提交"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(0, fakeChatModel.getCallCount(), "超限请求必须在调用 AI 之前被拒绝");
        assertEquals(20, answerCount(sessionId), "不得新增 ANSWER");
        assertEquals(20, analysisCount(sessionId), "不得新增 ANALYSIS");
        assertEquals(messagesBefore, interviewMessageMapper.selectCount(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))),
                "不得新增任何消息");
        assertEquals("WAIT_ANSWER", interviewSessionMapper.selectById(Long.valueOf(sessionId)).getStatus(),
                "被拒绝的请求不得改变会话状态");
    }

    // ==================== T-43：第 20 次保存并结束，第 21 次被拒绝 ====================

    @Test
    void t43_twentiethAnswerPersistsAndEnds_thenTwentyFirstRejected() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高"));
        // 已答 19 轮且 high 技能（Java）已覆盖，待回答的问题也是 Java
        String sessionId = prepareInProgressSession("Java", 19);
        assertEquals(19, answerCount(sessionId));

        fakeChatModel.respondWith(ANALYSIS_TEMPLATE.formatted("Java", "SUFFICIENT", "FOLLOW_UP"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "第 20 次回答"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("END"));

        assertEquals(20, answerCount(sessionId), "第 20 条回答必须正常落库");
        assertEquals(20, analysisCount(sessionId));
        assertEquals("END", interviewSessionMapper.selectById(Long.valueOf(sessionId)).getStatus());
        assertNotNull(interviewSessionMapper.selectById(Long.valueOf(sessionId)).getEndTime());

        // 第 21 次：状态已终态，直接拒绝，且不调用 AI
        fakeChatModel.reset();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "第 21 次回答"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
        assertEquals(0, fakeChatModel.getCallCount());
        assertEquals(20, answerCount(sessionId));
    }

    // ==================== T-38：第 20 次覆盖不完整也必须保存并结束 ====================

    @Test
    void t38_twentiethAnswerWithIncompleteCoverageStillPersistsAndEnds() throws Exception {
        // high 集合 = {Java, Spring Boot}，历史 19 轮只考察 Java → 覆盖不完整
        overrideJdAnalysis(jdJson("Java", "高", "Spring Boot", "高", "MySQL", "中"));
        String sessionId = prepareInProgressSession("Java", 19);

        fakeChatModel.respondWith(ANALYSIS_TEMPLATE.formatted("Java", "INSUFFICIENT", "FOLLOW_UP"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "第 20 次回答"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("END"));

        assertEquals(20, answerCount(sessionId), "覆盖不完整不得阻止第 20 条回答落库");
        assertEquals("END", interviewSessionMapper.selectById(Long.valueOf(sessionId)).getStatus(),
                "第 20 条回答之后必须无条件结束");
    }

    // ==================== T-37 / T-41a：第 3 轮覆盖最后一个 high 技能 → END ====================

    @Test
    void t37_thirdRoundCoversLastHighSkill_endsEvenIfAiSuggestsFollowUp() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高", "MySQL", "高"));
        fakeChatModel.enqueueResponses(
                QUESTION_JAVA_L3, ANALYSIS_FOLLOW_UP,
                QUESTION_JAVA_L4, ANALYSIS_SWITCH_MYSQL,
                QUESTION_MYSQL_L2, ANALYSIS_TEMPLATE.formatted("MySQL", "PARTIAL", "FOLLOW_UP"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "我了解一些 Java 并发概念。"));
        nextQuestion(sessionId);
        assertEquals("SWITCH", submitAnswer(sessionId, "慢查询先定位 SQL 再 explain。"));
        nextQuestion(sessionId);
        assertEquals("END", submitAnswer(sessionId, "索引失效包括最左前缀不满足、隐式类型转换等。"),
                "第 3 轮覆盖最后一个 high 技能后必须结束，AI 的 FOLLOW_UP 不得延长面试");

        assertEquals(9, interviewMessageMapper.selectCount(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))),
                "3 轮面试应恰好产生 9 条消息");
    }

    @Test
    void t41a_insufficientAnswerCoveringLastHighSkill_stillCountsAndEnds() throws Exception {
        overrideJdAnalysis(jdJson("Java", "高", "MySQL", "高"));
        fakeChatModel.enqueueResponses(
                QUESTION_JAVA_L3, ANALYSIS_TEMPLATE.formatted("Java", "INSUFFICIENT", "FOLLOW_UP"),
                QUESTION_JAVA_L4, ANALYSIS_SWITCH_MYSQL,
                QUESTION_MYSQL_L2, ANALYSIS_TEMPLATE.formatted("MySQL", "INSUFFICIENT", "FOLLOW_UP"));

        String sessionId = createSession();
        startSession(sessionId);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "不太清楚。"));
        nextQuestion(sessionId);
        assertEquals("SWITCH", submitAnswer(sessionId, "只记得部分内容。"));
        nextQuestion(sessionId);
        assertEquals("END", submitAnswer(sessionId, "索引失效场景记不全。"),
                "INSUFFICIENT 的回答仍然计入覆盖，覆盖完成 + 3 次有效回答即结束");
    }

    // ==================== T-39：同一道题重复提交 ====================

    @Test
    void t39_duplicateSubmitRejectedAndCountsUnchanged() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);

        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "第一次回答"));
        long answersAfterFirst = answerCount(sessionId);
        long analysesAfterFirst = analysisCount(sessionId);

        // 同一道题再次提交：状态已离开 WAIT_ANSWER，必须被拒绝且零写入
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "重复回答"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(answersAfterFirst, answerCount(sessionId), "重复提交不得增加回答计数");
        assertEquals(analysesAfterFirst, analysisCount(sessionId));
    }

    // ==================== T-26：手动结束不受最少回答次数限制 ====================

    @Test
    void t26_manualEndBeforeMinimumAnswers_endsImmediately() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);

        endSession(sessionId);
        assertEquals("END", interviewSessionMapper.selectById(Long.valueOf(sessionId)).getStatus());
        assertEquals(0, answerCount(sessionId), "手动结束不产生回答记录");
    }

}
