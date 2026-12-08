package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第一组阶段 D 的端到端验收：题目正文与目标技能一致性门禁（审计 F-06 / 决策 D-05）。
 *
 * <p>锁定四件事：
 * <ol>
 *   <li>强制改写 skill 标签<b>不算</b>一致——正文必须真的考察目标技能；</li>
 *   <li>规则优先：规则能判定时不调用模型（判定调用数 = 0）；</li>
 *   <li>每轮最多生成 2 次，两次都不一致必须明确失败；</li>
 *   <li>失败路径零写入：不落库题目、不产生回答、不影响覆盖与已考察技能。</li>
 * </ol>
 *
 * <p>出题调用与一致性判定调用分别计数（{@code getGenerationCalls()} / {@code getConsistencyJudgeCalls()}），
 * 判定调用不会被算成"第三次出题"。
 */
class FirstGroupConsistencyApiTests extends BaseFlowTest {

    private static final String QUESTION_TEMPLATE = """
            {"currentSkill":"%s","capabilityLevel":"%s","question":"%s","questionType":"%s","reason":"考察目标技能"}
            """;

    /** 正文不含任何 JD 技能名：规则无法判定，必须走 AI 兜底 */
    private static final String QUESTION_AMBIGUOUS = QUESTION_TEMPLATE.formatted(
            "Java", "L4", "线上接口响应变慢，你会如何排查和优化？", "SCENARIO");

    /** 正文问 MySQL（JD 中的其他技能），标签却写成目标技能 Java */
    private static final String QUESTION_BODY_MYSQL_LABEL_JAVA = QUESTION_TEMPLATE.formatted(
            "Java", "L2", "MySQL 索引失效的常见场景有哪些？", "PRINCIPLE");

    /** 正文问 Redis（JD 中的其他技能） */
    private static final String QUESTION_BODY_REDIS_LABEL_JAVA = QUESTION_TEMPLATE.formatted(
            "Java", "L3", "Redis 缓存与数据库如何保证一致性？", "SCENARIO");

    /** 标签不属于 JD（K8s），正文围绕 Java */
    private static final String QUESTION_LABEL_NOT_IN_JD = QUESTION_TEMPLATE.formatted(
            "K8s", "L3", "请介绍你项目中的 Java 并发实践", "PROJECT");

    private static final String VERDICT_INCONSISTENT =
            "{\"verdict\":\"INCONSISTENT\",\"reason\":\"正文与目标技能无关\"}";

    /** 判定无法确认：必须失败关闭，不得放行（审计 F-06 修正项） */
    private static final String VERDICT_UNDETERMINED =
            "{\"verdict\":\"UNDETERMINED\",\"reason\":\"仅凭正文无法判断考察技能\"}";

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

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

    private long messageCount(String sessionId) {
        return interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId)));
    }

    private long questionCount(String sessionId) {
        return interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .eq(InterviewMessage::getMessageType, "QUESTION"));
    }

    private long answerCount(String sessionId) {
        return interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .eq(InterviewMessage::getMessageType, "ANSWER"));
    }

    private String sessionStatus(String sessionId) {
        return interviewSessionMapper.selectById(Long.valueOf(sessionId)).getStatus();
    }

    /**
     * 一致性判定调用日志条数。
     *
     * 必须在独立事务（READ_COMMITTED）中查询：调用日志由 REQUIRES_NEW 独立提交，
     * 测试事务（REPEATABLE_READ）的快照早于该提交，直接查会读不到。
     */
    private long consistencyLogCount() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        Long count = template.execute(status -> aiCallLogMapper.selectCount(
                new LambdaQueryWrapper<AiCallLog>()
                        .eq(AiCallLog::getUserId, testUserId)
                        .eq(AiCallLog::getScene, AiCallRecorder.SCENE_QUESTION_CONSISTENCY)));
        return count == null ? 0 : count;
    }

    /**
     * 首题请求并断言失败（返回业务错误码 400）。
     */
    private void startExpectingFailure(String sessionId, String messageFragment) throws Exception {
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString(messageFragment)));
    }

    private void nextQuestionExpectingFailure(String sessionId, String messageFragment) throws Exception {
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/next-question")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString(messageFragment)));
    }

    // ==================== T-28：规则可直接判定不一致 → 生成 2 次、判定 0 次、零写入 ====================

    @Test
    @DisplayName("T-28 规则判定不一致：两次生成均失败，判定调用 0 次，题目零写入")
    void t28_ruleDetectsInconsistency_failsAfterTwoGenerationsWithoutJudgeCall() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_BODY_MYSQL_LABEL_JAVA, QUESTION_BODY_MYSQL_LABEL_JAVA);
        String sessionId = createSession();

        startExpectingFailure(sessionId, "不一致");

        assertEquals(2, fakeChatModel.getGenerationCalls(), "首次不一致必须重试一次，共 2 次生成");
        assertEquals(0, fakeChatModel.getConsistencyJudgeCalls(),
                "规则能判定时不得调用模型做一致性判定");
        assertEquals(0, messageCount(sessionId), "两次均不一致必须零写入");
        assertEquals("INIT", sessionStatus(sessionId), "失败不得推进状态机");
    }

    // ==================== T-28b：规则无法判定 → 判定 1 次后重试成功 ====================

    @Test
    @DisplayName("T-28b 规则无法判定：判定 1 次判为不一致 → 重试生成成功（生成 2、判定 1）")
    void t28b_undeterminedTriggersJudgeOnceThenRetrySucceeds() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_AMBIGUOUS, QUESTION_JAVA_L3);
        fakeChatModel.enqueueConsistencyResponses(VERDICT_INCONSISTENT);
        String sessionId = createSession();

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.content").value("请介绍你项目中的Java并发实践"));

        assertEquals(2, fakeChatModel.getGenerationCalls());
        assertEquals(1, fakeChatModel.getConsistencyJudgeCalls(),
                "第二轮规则已能判定一致，不应再次调用判定");
        assertEquals(1, questionCount(sessionId), "最终只落库一条题目");
        assertEquals("WAIT_ANSWER", sessionStatus(sessionId));
        assertEquals(1L, consistencyLogCount(), "判定调用必须以独立场景写入调用日志");
    }

    // ==================== T-29：第二次生成的正文 / 层级 / 类型被采用 ====================

    @Test
    @DisplayName("T-29 第二次生成一致：采用第二次的正文、层级、类型，skill 用后端目标值")
    void t29_secondGenerationAccepted_usesItsBodyLevelAndType() throws Exception {
        String secondQuestion = QUESTION_TEMPLATE.formatted(
                "Java", "L4", "给出一个 Java 并发扣减库存的场景，说明你的方案与取舍。", "SCENARIO");
        fakeChatModel.enqueueResponses(QUESTION_BODY_MYSQL_LABEL_JAVA, secondQuestion);
        String sessionId = createSession();

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.content")
                        .value("给出一个 Java 并发扣减库存的场景，说明你的方案与取舍。"))
                .andExpect(jsonPath("$.data.level").value("L4"))
                .andExpect(jsonPath("$.data.skill").value("Java"))
                .andExpect(jsonPath("$.data.structuredData.questionType").value("SCENARIO"));

        assertEquals(2, fakeChatModel.getGenerationCalls());
        assertEquals(0, fakeChatModel.getConsistencyJudgeCalls());
    }

    // ==================== T-30：两次生成均不一致（判定兜底路径）→ 明确失败 ====================

    @Test
    @DisplayName("T-30 两次生成均不一致：生成 2、判定 2，明确失败且不计入覆盖")
    void t30_bothGenerationsInconsistent_failsAndDoesNotAffectCoverage() throws Exception {
        // 先正常开始并答一轮，形成"已覆盖 Java"的历史
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "我了解一些 Java 并发概念。"));
        long messagesBefore = messageCount(sessionId);
        assertEquals(3, messagesBefore, "1 轮完整三元组 = 3 条消息");

        // 追问出题：两次都是"规则无法判定 + 判定为不一致"
        fakeChatModel.reset();
        fakeChatModel.enqueueResponses(QUESTION_AMBIGUOUS, QUESTION_AMBIGUOUS);
        fakeChatModel.enqueueConsistencyResponses(VERDICT_INCONSISTENT, VERDICT_INCONSISTENT);

        nextQuestionExpectingFailure(sessionId, "不一致");

        assertEquals(2, fakeChatModel.getGenerationCalls());
        assertEquals(2, fakeChatModel.getConsistencyJudgeCalls(), "每轮生成最多一次判定，两轮共 2 次");
        assertEquals(messagesBefore, messageCount(sessionId), "失败不得写入任何消息");
        assertEquals(1, questionCount(sessionId), "失败不得新增题目");
        assertEquals("FOLLOW_UP", sessionStatus(sessionId), "失败不得改变会话状态");
    }

    // ==================== T-31：一致性校验失败不影响覆盖与回答计数 ====================

    @Test
    @DisplayName("T-31 一致性校验失败：analyzedSkills 与 answeredCount 均不变")
    void t31_consistencyFailure_leavesCoverageAndAnswerCountUntouched() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "我了解一些 Java 并发概念。"));

        // 规则判定不一致的两连败
        fakeChatModel.reset();
        fakeChatModel.enqueueResponses(QUESTION_BODY_REDIS_LABEL_JAVA, QUESTION_BODY_REDIS_LABEL_JAVA);
        nextQuestionExpectingFailure(sessionId, "不一致");

        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answeredCount").value(1))
                .andExpect(jsonPath("$.data.analyzedSkills.length()").value(1))
                .andExpect(jsonPath("$.data.analyzedSkills[0]").value("Java"))
                .andExpect(jsonPath("$.data.status").value("FOLLOW_UP"));
        assertEquals(1, answerCount(sessionId), "失败的出题不得产生回答");
    }

    // ==================== T-32：AI 返回的标签不属于 JD ====================

    @Test
    @DisplayName("T-32 标签为 K8s（不在 JD）：落库 skill 必须为合法目标技能，标签不参与正文判定")
    void t32_labelNotInJd_overwrittenWithTargetSkill() throws Exception {
        fakeChatModel.respondWith(QUESTION_LABEL_NOT_IN_JD);
        String sessionId = createSession();

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.skill").value("Java"))
                .andExpect(jsonPath("$.data.content").value("请介绍你项目中的 Java 并发实践"));

        assertEquals("Java", interviewMessageMapper.selectList(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                                .eq(InterviewMessage::getMessageType, "QUESTION"))
                .get(0).getSkill(), "越界标签必须被后端目标技能覆盖");
        assertEquals(1, fakeChatModel.getGenerationCalls(), "正文一致时不需要重试");
        assertEquals(0, fakeChatModel.getConsistencyJudgeCalls());
    }

    // ==================== T-45：标签是 Java，正文实际询问 MySQL ====================

    @Test
    @DisplayName("T-45 标签正确但正文问 MySQL：规则判不一致，重试后仍失败，判定 0 次")
    void t45_correctLabelButWrongBody_ruleRejectsWithoutJudge() throws Exception {
        // 标签与目标技能完全一致（Java），只有正文跑偏 —— 仅凭标签"看起来一致"正是审计 F-06 的问题
        fakeChatModel.enqueueResponses(QUESTION_BODY_MYSQL_LABEL_JAVA, QUESTION_BODY_MYSQL_LABEL_JAVA);
        String sessionId = createSession();

        startExpectingFailure(sessionId, "不一致");

        assertEquals(2, fakeChatModel.getGenerationCalls());
        assertEquals(0, fakeChatModel.getConsistencyJudgeCalls());
        assertEquals(0, messageCount(sessionId));
        assertEquals("INIT", sessionStatus(sessionId));
    }

    // ==================== UNDETERMINED 失败关闭（验收修正项） ====================

    @Test
    @DisplayName("判定返回 UNDETERMINED：题目不得通过，零写入，生成≤2、判定单独计数")
    void undeterminedVerdict_failsClosedWithoutWritingQuestion() throws Exception {
        // 规则无法判定（正文无任何 JD 技能名）→ 调用 AI 判定 → AI 也无法确认
        fakeChatModel.enqueueResponses(QUESTION_AMBIGUOUS);
        fakeChatModel.enqueueConsistencyResponses(VERDICT_UNDETERMINED);
        String sessionId = createSession();

        startExpectingFailure(sessionId, "无法确认");

        assertEquals(0, messageCount(sessionId), "未经确认一致的题目必须零写入（QUESTION 不得落库）");
        assertEquals(0, questionCount(sessionId), "不得写入 QUESTION");
        assertEquals(0, answerCount(sessionId), "不得写入 ANSWER");
        assertEquals("INIT", sessionStatus(sessionId), "失败不得推进状态机");
        assertEquals(1, fakeChatModel.getGenerationCalls(), "失败关闭发生在首次生成后，生成次数不得超过 2 次");
        assertEquals(1, fakeChatModel.getConsistencyJudgeCalls(), "判定调用独立计数，且不计入生成调用");
    }

    @Test
    @DisplayName("判定返回 UNDETERMINED（追问阶段）：有效回答次数与技能覆盖均不变")
    void undeterminedVerdict_doesNotIncreaseValidAnswersOrCoverage() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);
        fakeChatModel.respondWith(ANALYSIS_FOLLOW_UP);
        assertEquals("FOLLOW_UP", submitAnswer(sessionId, "我了解一些 Java 并发概念。"));
        long messagesBefore = messageCount(sessionId);
        long questionsBefore = questionCount(sessionId);

        fakeChatModel.reset();
        fakeChatModel.enqueueResponses(QUESTION_AMBIGUOUS);
        fakeChatModel.enqueueConsistencyResponses(VERDICT_UNDETERMINED);
        nextQuestionExpectingFailure(sessionId, "无法确认");

        assertEquals(messagesBefore, messageCount(sessionId), "失败不得写入任何消息");
        assertEquals(questionsBefore, questionCount(sessionId), "不得写入 QUESTION");
        assertEquals(1, fakeChatModel.getGenerationCalls());
        assertEquals(1, fakeChatModel.getConsistencyJudgeCalls());
        mockMvc.perform(authorized(get("/interview-sessions/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answeredCount").value(1))
                .andExpect(jsonPath("$.data.analyzedSkills.length()").value(1))
                .andExpect(jsonPath("$.data.analyzedSkills[0]").value("Java"))
                .andExpect(jsonPath("$.data.status").value("FOLLOW_UP"));
    }

    // ==================== T-40（回归）：AI 失败零写入 ====================

    @Test
    @DisplayName("T-40 出题调用失败：零写入，状态与回答计数不变")
    void t40_questionGenerationFailure_writesNothing() throws Exception {
        fakeChatModel.failWith(new IllegalStateException("模型调用失败"));
        String sessionId = createSession();

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(0, messageCount(sessionId));
        assertEquals(0, answerCount(sessionId));
        assertEquals("INIT", sessionStatus(sessionId));
    }

    @Test
    @DisplayName("T-40 回答分析调用失败：零写入，回答计数不变")
    void t40_answerAnalysisFailure_writesNothing() throws Exception {
        fakeChatModel.respondWith(QUESTION_JAVA_L3);
        String sessionId = createSession();
        startSession(sessionId);

        fakeChatModel.reset();
        fakeChatModel.failWith(new IllegalStateException("模型调用失败"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("content", "回答内容"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(0, answerCount(sessionId), "分析失败不得写入 ANSWER");
        assertEquals(1, messageCount(sessionId), "只保留首题消息");
        assertEquals("WAIT_ANSWER", sessionStatus(sessionId), "状态可安全重试");
    }

}
