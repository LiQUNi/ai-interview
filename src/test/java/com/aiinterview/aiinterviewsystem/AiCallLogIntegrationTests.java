package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.AiCallLog;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.PracticeQuestion;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.entity.WeakPoint;
import com.aiinterview.aiinterviewsystem.mapper.AiCallLogMapper;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.PracticeQuestionMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
import com.aiinterview.aiinterviewsystem.mapper.WeakPointMapper;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AI 调用日志接入集成测试：
 * 验证六个调用点"每次 AI 调用尝试至多一条日志"、成功/失败分类与元数据保留、
 * 幂等路径不产生日志、成功日志在业务事务回滚后仍保留。
 *
 * 注意：本类覆盖基类的 @Transactional（NOT_SUPPORTED）——
 * AiCallLogService 以 REQUIRES_NEW 独立提交的日志行不随测试事务回滚，
 * 且测试事务的 REPEATABLE_READ 快照读不到已独立提交的行，
 * 必须脱离测试事务才能断言日志内容。
 * 代价是所有业务数据（基类 setUpBase 及各流程写入）不再自动回滚，
 * 由 @AfterEach 按测试用户显式清理（含 REQUIRES_NEW 提交的 ai_call_log 行）。
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AiCallLogIntegrationTests extends BaseFlowTest {

    /**
     * 三题但题型重复（缺 SCENARIO）：通过 jakarta 结构校验（恰好3题），
     * 被业务层题型完备性校验（恰好 CONCEPT/PRINCIPLE/SCENARIO 各一题）拒绝。
     */
    private static final String PRACTICE_DUPLICATE_TYPES_JSON = """
            {"questions":[
              {"questionType":"CONCEPT","title":"概念题","questionContent":"解释概念","trainingGoal":"掌握概念","referenceAnswerPoints":["要点"]},
              {"questionType":"CONCEPT","title":"概念题二","questionContent":"再解释概念","trainingGoal":"掌握概念","referenceAnswerPoints":["要点"]},
              {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释原理","trainingGoal":"掌握原理","referenceAnswerPoints":["要点"]}
            ]}
            """;

    private static final String PRACTICE_JSON = """
            {"questions":[
              {"questionType":"CONCEPT","title":"Java内存模型核心概念","questionContent":"请解释Java内存模型的可见性、有序性与原子性。","trainingGoal":"掌握JMM核心概念","referenceAnswerPoints":["happens-before","volatile语义"]},
              {"questionType":"PRINCIPLE","title":"volatile实现原理","questionContent":"volatile如何保证可见性与有序性？","trainingGoal":"理解原理","referenceAnswerPoints":["内存屏障","MESI协议"]},
              {"questionType":"SCENARIO","title":"并发扣减库存场景","questionContent":"高并发下扣减库存如何避免超卖？给出方案并说明理由。","trainingGoal":"场景应用","referenceAnswerPoints":["乐观锁","分布式锁"]}
            ]}
            """;

    @Autowired
    private AiCallLogMapper aiCallLogMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private WeakPointMapper weakPointMapper;

    @Autowired
    private PracticeQuestionMapper practiceQuestionMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private InterviewSessionMapper interviewSessionMapper;

    @Autowired
    private InterviewMessageMapper interviewMessageMapper;

    @Autowired
    private ResumeMapper resumeMapper;

    @Autowired
    private ResumeAnalysisMapper resumeAnalysisMapper;

    @Autowired
    private JobDescriptionMapper jobDescriptionMapper;

    @Autowired
    private JobDescriptionVersionMapper jobDescriptionVersionMapper;

    @Autowired
    private JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @AfterEach
    void cleanupAllTestData() {
        // 显式清理本测试用户产生的全部数据（无 @Transactional 回滚，REQUIRES_NEW 日志行同样只删本用户）
        aiCallLogMapper.delete(userQuery(AiCallLog::getUserId));
        practiceQuestionMapper.delete(userQuery(PracticeQuestion::getUserId));
        weakPointMapper.delete(userQuery(WeakPoint::getUserId));
        answerScoreMapper.delete(userQuery(
                com.aiinterview.aiinterviewsystem.entity.AnswerScore::getUserId));
        sessionSummaryMapper.delete(userQuery(SessionSummary::getUserId));

        List<InterviewSession> sessions = interviewSessionMapper.selectList(
                new LambdaQueryWrapper<InterviewSession>().eq(InterviewSession::getUserId, testUserId));
        if (!sessions.isEmpty()) {
            List<Long> sessionIds = sessions.stream().map(InterviewSession::getId).toList();
            interviewMessageMapper.delete(new LambdaQueryWrapper<InterviewMessage>()
                    .in(InterviewMessage::getSessionId, sessionIds));
            interviewSessionMapper.delete(new LambdaQueryWrapper<InterviewSession>()
                    .in(InterviewSession::getId, sessionIds));
        }

        List<Resume> resumes = resumeMapper.selectList(
                new LambdaQueryWrapper<Resume>().eq(Resume::getUserId, testUserId));
        if (!resumes.isEmpty()) {
            List<Long> resumeIds = resumes.stream().map(Resume::getId).toList();
            resumeAnalysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
                    .in(ResumeAnalysis::getResumeId, resumeIds));
            resumeMapper.delete(new LambdaQueryWrapper<Resume>().in(Resume::getId, resumeIds));
        }

        List<JobDescription> jds = jobDescriptionMapper.selectList(
                new LambdaQueryWrapper<JobDescription>().eq(JobDescription::getUserId, testUserId));
        if (!jds.isEmpty()) {
            List<Long> jdIds = jds.stream().map(JobDescription::getId).toList();
            List<JobDescriptionVersion> versions = jobDescriptionVersionMapper.selectList(
                    new LambdaQueryWrapper<JobDescriptionVersion>()
                            .in(JobDescriptionVersion::getJobDescriptionId, jdIds));
            if (!versions.isEmpty()) {
                List<Long> versionIds = versions.stream().map(JobDescriptionVersion::getId).toList();
                jobDescriptionAnalysisMapper.delete(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .in(JobDescriptionAnalysis::getJobDescriptionVersionId, versionIds));
                jobDescriptionVersionMapper.delete(new LambdaQueryWrapper<JobDescriptionVersion>()
                        .in(JobDescriptionVersion::getId, versionIds));
            }
            jobDescriptionMapper.delete(new LambdaQueryWrapper<JobDescription>()
                    .in(JobDescription::getId, jdIds));
        }

        userMapper.deleteById(testUserId);
    }

    private <T> LambdaQueryWrapper<T> userQuery(com.baomidou.mybatisplus.core.toolkit.support.SFunction<T, ?> column) {
        return new LambdaQueryWrapper<T>().eq(column, testUserId);
    }

    private Long testJdId() {
        return jobDescriptionMapper.selectList(new LambdaQueryWrapper<JobDescription>()
                        .eq(JobDescription::getUserId, testUserId)
                        .orderByAsc(JobDescription::getId))
                .stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("基类应已准备 JD"))
                .getId();
    }

    private long countLogs(String scene) {
        return aiCallLogMapper.selectCount(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getUserId, testUserId)
                .eq(AiCallLog::getScene, scene));
    }

    private AiCallLog latestLog(String scene) {
        return aiCallLogMapper.selectList(new LambdaQueryWrapper<AiCallLog>()
                        .eq(AiCallLog::getUserId, testUserId)
                        .eq(AiCallLog::getScene, scene)
                        .orderByDesc(AiCallLog::getId))
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("未找到" + scene + "日志"));
    }

    private ChatResponseMetadata metadata(String model, int prompt, int completion, int total) {
        return ChatResponseMetadata.builder()
                .model(model)
                .usage(new DefaultUsage(prompt, completion, total))
                .build();
    }

    // ==================== JD 分析场景 ====================

    @Test
    void jdAnalyze_success_recordsOneLogWithMetadata() throws Exception {
        fakeChatModel.respondWithMetadata(JD_ANALYSIS_JSON, metadata("deepseek-chat", 100, 200, 300));

        mockMvc.perform(authorized(post("/job-descriptions/" + testJdId() + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        assertEquals(1, countLogs("JD_ANALYSIS"), "每次 AI 调用尝试恰好一条日志");
        AiCallLog log = latestLog("JD_ANALYSIS");
        assertEquals(AiCallLog.STATUS_SUCCESS, log.getStatus());
        assertEquals("deepseek", log.getProvider());
        assertEquals("deepseek-chat", log.getModel());
        assertEquals(100, log.getPromptTokens());
        assertEquals(200, log.getCompletionTokens());
        assertEquals(300, log.getTotalTokens());
        assertEquals("JD_VERSION", log.getBusinessType());
        assertEquals(jdVersionId, log.getBusinessId());
        assertNotNull(log.getStartTime());
        assertNotNull(log.getEndTime());
        assertNull(log.getErrorType());
        assertNull(log.getErrorMessage());
    }

    @Test
    void jdAnalyze_invalidJson_recordsJSON_PARSE_withMetadataPreserved() throws Exception {
        // 非法 JSON 但响应元数据齐全：失败日志仍保留已获取的模型与 Token
        fakeChatModel.respondWithMetadata("这不是JSON，只是一段自然语言。", metadata("deepseek-chat", 40, 10, 50));

        mockMvc.perform(authorized(post("/job-descriptions/" + testJdId() + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("JSON")));

        assertEquals(1, countLogs("JD_ANALYSIS"));
        AiCallLog log = latestLog("JD_ANALYSIS");
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("JSON_PARSE", log.getErrorType());
        assertEquals("deepseek-chat", log.getModel(), "解析失败也应保留已获取的模型元数据");
        assertEquals(40, log.getPromptTokens(), "解析失败也应保留已获取的 Token 元数据");
        assertEquals(10, log.getCompletionTokens());
        assertEquals(50, log.getTotalTokens());
    }

    @Test
    void jdAnalyze_missingField_recordsSTRUCTURE_INVALID() throws Exception {
        fakeChatModel.respondWithMetadata("{\"position\":\"Java工程师\"}",
                metadata("deepseek-chat", 30, 20, 50));

        mockMvc.perform(authorized(post("/job-descriptions/" + testJdId() + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("缺少必要字段")));

        assertEquals(1, countLogs("JD_ANALYSIS"));
        AiCallLog log = latestLog("JD_ANALYSIS");
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("STRUCTURE_INVALID", log.getErrorType());
        assertEquals("deepseek-chat", log.getModel(), "结构校验失败也应保留模型元数据");
        assertEquals(30, log.getPromptTokens());
    }

    @Test
    void jdAnalyze_providerError_recordsAPI_ERROR_exactlyOneRow() throws Exception {
        fakeChatModel.failWith(new NonTransientAiException("401 - Unauthorized"));

        mockMvc.perform(authorized(post("/job-descriptions/" + testJdId() + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("AI调用失败")));

        assertEquals(1, countLogs("JD_ANALYSIS"), "Provider 失败恰好一条日志，不产生重复记录");
        AiCallLog log = latestLog("JD_ANALYSIS");
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("API_ERROR", log.getErrorType());
        assertEquals("deepseek", log.getProvider());
        assertNull(log.getModel(), "Provider 失败无法获得模型元数据时为 null");
        assertNull(log.getPromptTokens(), "Provider 失败无法获得 Token 元数据时为 null");
    }

    // ==================== 评估场景（业务校验失败） ====================

    @Test
    void evaluation_businessValidationFailure_recordsBUSINESS_VALIDATION() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        // 篡改一个 messageId：AI 输出与面试记录不一致 → 业务校验失败
        List<Long> wrongIds = new ArrayList<>(ids);
        wrongIds.set(0, wrongIds.get(0) + 9999);
        fakeChatModel.enqueueResponses(evaluationResponse(wrongIds,
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0")),
                List.of(new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"),
                        new BigDecimal("6.0"), new BigDecimal("6.0"))));

        // 同步执行器（测试）：校验失败在请求线程内落定为任务失败状态 + 固定安全摘要
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.reportStatus").value(3))
                .andExpect(jsonPath("$.data.reportErrorMessage").value("AI 评分结果未通过校验，请重试"));

        assertEquals(1, countLogs("EVALUATION"));
        AiCallLog log = latestLog("EVALUATION");
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("BUSINESS_VALIDATION", log.getErrorType());
        assertEquals("INTERVIEW_SESSION", log.getBusinessType());
        assertEquals(Long.valueOf(sessionId), log.getBusinessId());
    }

    @Test
    void reportPreconditionFailure_noLogRow() throws Exception {
        // 会话未结束：调用前被业务规则拒绝，AI 未发起，不得误记调用日志
        String sessionId = createSession();
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("尚未结束")));
        assertEquals(0, countLogs("EVALUATION"), "调用前失败不得误记 AI 调用日志");
    }

    @Test
    void idempotentReport_noNewLogRow() throws Exception {
        String sessionId = completeSessionWithReport(
                new BigDecimal("6.0"), new BigDecimal("6.0"), new BigDecimal("6.0"));
        assertEquals(1, countLogs("EVALUATION"));

        // 再次生成：已有报告直接返回，不调用 AI，不产生新日志
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        assertEquals(1, countLogs("EVALUATION"), "幂等路径不得产生新的 AI 调用日志");
    }

    // ==================== 练习场景 ====================

    @Test
    void practice_businessValidationFailure_recordsBUSINESS_VALIDATION() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses(PRACTICE_DUPLICATE_TYPES_JSON);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("题型不完整")));

        assertEquals(1, countLogs("PRACTICE_GENERATION"));
        AiCallLog log = latestLog("PRACTICE_GENERATION");
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("BUSINESS_VALIDATION", log.getErrorType());
        assertEquals("WEAK_POINT", log.getBusinessType());
        assertEquals(weakPointId, log.getBusinessId());
    }

    @Test
    void idempotentPractice_noNewLogRow() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses(PRACTICE_JSON);
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        assertEquals(1, countLogs("PRACTICE_GENERATION"));

        // 再次生成：已有题目直接返回；清空 AI 队列，若误调 AI 会因空响应失败
        fakeChatModel.reset();
        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        assertEquals(1, countLogs("PRACTICE_GENERATION"), "幂等路径不得产生新的 AI 调用日志");
    }

    @Test
    void practice_blankSkill_noAiCall_noLogRow() throws Exception {
        // 技能缺失属于调用前的业务前置校验：AI 未发起，不得误记日志
        Long weakPointId = insertWeakPoint("   ", WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses(PRACTICE_JSON);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("技能信息缺失")));

        assertEquals(0, countLogs("PRACTICE_GENERATION"), "调用前拒绝不得产生 AI 调用日志");
        assertEquals(0, fakeChatModel.getCallCount(), "调用前拒绝不得发起 AI 调用");
    }

    @Test
    void practice_nullElement_recordsSTRUCTURE_INVALID() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses("""
                {"questions":[null,
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("内容为空")));

        assertEquals(1, countLogs("PRACTICE_GENERATION"));
        AiCallLog log = latestLog("PRACTICE_GENERATION");
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("STRUCTURE_INVALID", log.getErrorType(), "null 元素必须归类为结构化错误，而非 UNEXPECTED");
        assertEquals(weakPointId, log.getBusinessId());
    }

    @Test
    void practice_noValidAnswerPoints_recordsSTRUCTURE_INVALID() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.enqueueResponses("""
                {"questions":[
                  {"questionType":"CONCEPT","title":"概念题","questionContent":"解释核心概念","trainingGoal":"掌握概念","referenceAnswerPoints":[]},
                  {"questionType":"PRINCIPLE","title":"原理题","questionContent":"解释实现原理","trainingGoal":"理解原理","referenceAnswerPoints":["机制一"]},
                  {"questionType":"SCENARIO","title":"场景题","questionContent":"给出线上场景的解决方案","trainingGoal":"场景应用","referenceAnswerPoints":["方案一"]}
                ]}
                """);

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("缺少有效参考答案要点")));

        AiCallLog log = latestLog("PRACTICE_GENERATION");
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("STRUCTURE_INVALID", log.getErrorType(), "空参考答案要点不得静默落库");
    }

    @Test
    void practice_success_recordsSUCCESSWithMetadata() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.respondWithMetadata(PRACTICE_JSON, metadata("deepseek-chat", 120, 240, 360));

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));

        assertEquals(1, countLogs("PRACTICE_GENERATION"));
        AiCallLog log = latestLog("PRACTICE_GENERATION");
        assertEquals(AiCallLog.STATUS_SUCCESS, log.getStatus());
        assertEquals("deepseek", log.getProvider());
        assertEquals("deepseek-chat", log.getModel());
        assertEquals(120, log.getPromptTokens());
        assertEquals(240, log.getCompletionTokens());
        assertEquals(360, log.getTotalTokens());
        assertNull(log.getErrorType());
    }

    @Test
    void practice_emptyResponse_recordsEMPTY_RESPONSE_noWrite() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.respondWithMetadata("", metadata("deepseek-chat", 30, 0, 30));

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("AI返回空结果"))
                .andExpect(jsonPath("$.data").value(nullValue()));

        assertEquals(0L, practiceRowCount(weakPointId), "空响应不得写入练习题");
        assertEquals(1, fakeChatModel.getGenerationCalls(), "空响应场景只应发生一次题目生成调用");
        assertEquals(1, fakeChatModel.getCallCount());
        assertEquals(1, countLogs("PRACTICE_GENERATION"), "空响应应恰好记录一条练习调用日志");

        AiCallLog log = practiceLog(weakPointId);
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("EMPTY_RESPONSE", log.getErrorType(), "空响应不得被归类为 JSON_PARSE 或其它错误");
        assertEquals("deepseek", log.getProvider());
        assertEquals("deepseek-chat", log.getModel());
        assertEquals(30, log.getPromptTokens());
        assertEquals(0, log.getCompletionTokens());
        assertEquals(30, log.getTotalTokens());
        assertEquals("WEAK_POINT", log.getBusinessType());
        assertEquals(weakPointId, log.getBusinessId());
        assertEquals("AI返回空结果", log.getErrorMessage());
    }

    @Test
    void practice_invalidJson_recordsJSON_PARSE_noWrite_noRawText() throws Exception {
        Long weakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.respondWithMetadata("这不是JSON，只是一段自然语言。",
                metadata("deepseek-chat", 40, 10, 50));

        mockMvc.perform(authorized(post("/weak-points/" + weakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("AI返回内容无法解析为JSON"))
                .andExpect(jsonPath("$.data").value(nullValue()));

        assertEquals(0L, practiceRowCount(weakPointId), "JSON 解析失败不得写入练习题");
        assertEquals(1, fakeChatModel.getGenerationCalls());
        assertEquals(1, fakeChatModel.getCallCount());
        assertEquals(1, countLogs("PRACTICE_GENERATION"));

        AiCallLog log = practiceLog(weakPointId);
        assertEquals(AiCallLog.STATUS_FAILURE, log.getStatus());
        assertEquals("JSON_PARSE", log.getErrorType());
        assertEquals("deepseek", log.getProvider());
        assertEquals("deepseek-chat", log.getModel());
        assertEquals(40, log.getPromptTokens());
        assertEquals(10, log.getCompletionTokens());
        assertEquals(50, log.getTotalTokens());
        assertEquals("WEAK_POINT", log.getBusinessType());
        assertEquals(weakPointId, log.getBusinessId());
        assertEquals("AI返回内容无法解析为JSON", log.getErrorMessage());
        assertFalse(log.getErrorMessage().contains("这不是JSON"), "日志错误信息不得包含原始响应正文");
    }

    @Test
    void practice_titleBoundary_acceptedAt200_rejectedAt201() throws Exception {
        // 成功边界：200 字符合法，三题落库
        Long acceptedWeakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.respondWithMetadata(practiceJson("A".repeat(200), "掌握概念"),
                metadata("deepseek-chat", 120, 240, 360));

        mockMvc.perform(authorized(post("/weak-points/" + acceptedWeakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));

        assertEquals(3L, practiceRowCount(acceptedWeakPointId));
        List<PracticeQuestion> acceptedRows = practiceRows(acceptedWeakPointId);
        assertTrue(acceptedRows.stream().allMatch(question -> question.getTitle().length() == 200),
                "200 字符 title 应原样落库");
        AiCallLog acceptedLog = practiceLog(acceptedWeakPointId);
        assertEquals(AiCallLog.STATUS_SUCCESS, acceptedLog.getStatus());
        assertEquals("deepseek-chat", acceptedLog.getModel());

        // 失败边界：201 字符非法，零写入
        Long rejectedWeakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.respondWithMetadata(practiceJson("A".repeat(201), "掌握概念"),
                metadata("deepseek-chat", 120, 240, 360));

        mockMvc.perform(authorized(post("/weak-points/" + rejectedWeakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("title长度不能超过200个字符")))
                .andExpect(jsonPath("$.data").value(nullValue()));

        assertEquals(0L, practiceRowCount(rejectedWeakPointId));
        AiCallLog rejectedLog = practiceLog(rejectedWeakPointId);
        assertEquals(AiCallLog.STATUS_FAILURE, rejectedLog.getStatus());
        assertEquals("STRUCTURE_INVALID", rejectedLog.getErrorType());
        assertTrue(rejectedLog.getErrorMessage().contains("title长度不能超过200个字符"));

        assertEquals(2, fakeChatModel.getGenerationCalls());
        assertEquals(2, countLogs("PRACTICE_GENERATION"));
    }

    @Test
    void practice_trainingGoalBoundary_acceptedAt500_rejectedAt501() throws Exception {
        // 成功边界：500 字符合法，三题落库
        Long acceptedWeakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.respondWithMetadata(practiceJson("Java并发题", "G".repeat(500)),
                metadata("deepseek-chat", 120, 240, 360));

        mockMvc.perform(authorized(post("/weak-points/" + acceptedWeakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3));

        assertEquals(3L, practiceRowCount(acceptedWeakPointId));
        List<PracticeQuestion> acceptedRows = practiceRows(acceptedWeakPointId);
        assertTrue(acceptedRows.stream().allMatch(question -> question.getTrainingGoal().length() == 500),
                "500 字符 trainingGoal 应原样落库");
        AiCallLog acceptedLog = practiceLog(acceptedWeakPointId);
        assertEquals(AiCallLog.STATUS_SUCCESS, acceptedLog.getStatus());
        assertEquals("deepseek-chat", acceptedLog.getModel());

        // 失败边界：501 字符非法，零写入
        Long rejectedWeakPointId = insertWeakPoint(WeakPoint.STATUS_ACTIVE);
        fakeChatModel.respondWithMetadata(practiceJson("Java并发题", "G".repeat(501)),
                metadata("deepseek-chat", 120, 240, 360));

        mockMvc.perform(authorized(post("/weak-points/" + rejectedWeakPointId + "/practice-questions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("trainingGoal长度不能超过500个字符")))
                .andExpect(jsonPath("$.data").value(nullValue()));

        assertEquals(0L, practiceRowCount(rejectedWeakPointId));
        AiCallLog rejectedLog = practiceLog(rejectedWeakPointId);
        assertEquals(AiCallLog.STATUS_FAILURE, rejectedLog.getStatus());
        assertEquals("STRUCTURE_INVALID", rejectedLog.getErrorType());
        assertTrue(rejectedLog.getErrorMessage().contains("trainingGoal长度不能超过500个字符"));

        assertEquals(2, fakeChatModel.getGenerationCalls());
        assertEquals(2, countLogs("PRACTICE_GENERATION"));
    }

    // ==================== 成功日志与业务事务隔离 ====================

    @Test
    void successLogSurvivesBusinessTransactionRollback() throws Exception {
        fakeChatModel.respondWithMetadata(JD_ANALYSIS_JSON, metadata("deepseek-chat", 100, 200, 300));

        // 真实事务行为验证：外层业务事务显式回滚（AI 调用与业务写入都在其内），
        // 成功日志已由 REQUIRES_NEW 独立提交，必须保留且只有一条；业务写入必须回滚
        transactionTemplate.execute(statusTx -> {
            try {
                mockMvc.perform(authorized(post("/job-descriptions/" + testJdId() + "/analyze")))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.code").value(200));
            } catch (Exception e) {
                throw new IllegalStateException("analyze 请求失败", e);
            }
            statusTx.setRollbackOnly();
            return null;
        });

        assertEquals(1, countLogs("JD_ANALYSIS"), "业务事务回滚后，独立事务写入的成功日志应保留");
        assertEquals(AiCallLog.STATUS_SUCCESS, latestLog("JD_ANALYSIS").getStatus());
        // 业务写入已随外层事务回滚：仅剩基类 seeded 的一条分析记录，版本状态保持 2
        assertEquals(1, jobDescriptionAnalysisMapper.selectCount(new LambdaQueryWrapper<JobDescriptionAnalysis>()
                .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, jdVersionId)));
        assertEquals(2, jobDescriptionVersionMapper.selectById(jdVersionId).getStatus());
    }

    /** 直接插入一条活跃薄弱点（与 PracticeApiTests 同款，薄弱点只在低分时由规则引擎产生） */
    private Long insertWeakPoint(String status) {
        return insertWeakPoint("Java", status);
    }

    private Long insertWeakPoint(String skill, String status) {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        WeakPoint weakPoint = new WeakPoint();
        weakPoint.setUserId(testUserId);
        weakPoint.setSkill(skill);
        weakPoint.setWeaknessType("DEPTH");
        weakPoint.setDescription("Java原理深度不足");
        weakPoint.setEvidenceSummary("低分证据");
        weakPoint.setStatus(status);
        weakPoint.setLowScoreCount(2);
        weakPoint.setHighScoreCount(0);
        weakPoint.setConsecutivePassCount(0);
        weakPoint.setCreateTime(now);
        weakPoint.setUpdateTime(now);
        weakPointMapper.insert(weakPoint);
        return weakPoint.getId();
    }

    /** 构造覆盖三种题型的完整练习 JSON；三题共用同一 title / trainingGoal，便于长度边界断言。 */
    private static String practiceJson(String title, String trainingGoal) {
        return """
                {"questions":[
                  {"questionType":"CONCEPT","title":"%s","questionContent":"解释核心概念","trainingGoal":"%s","referenceAnswerPoints":["要点一"]},
                  {"questionType":"PRINCIPLE","title":"%s","questionContent":"解释实现原理","trainingGoal":"%s","referenceAnswerPoints":["要点二"]},
                  {"questionType":"SCENARIO","title":"%s","questionContent":"给出线上场景的解决方案","trainingGoal":"%s","referenceAnswerPoints":["方案一"]}
                ]}
                """.formatted(title, trainingGoal, title, trainingGoal, title, trainingGoal);
    }

    /** 按 businessId 精确定位本次练习调用日志，避免依赖全局最新记录。 */
    private AiCallLog practiceLog(Long weakPointId) {
        List<AiCallLog> logs = aiCallLogMapper.selectList(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getUserId, testUserId)
                .eq(AiCallLog::getScene, "PRACTICE_GENERATION")
                .eq(AiCallLog::getBusinessId, weakPointId)
                .orderByDesc(AiCallLog::getId));
        assertEquals(1, logs.size(), "本次练习调用应恰好一条日志");
        return logs.get(0);
    }

    private List<PracticeQuestion> practiceRows(Long weakPointId) {
        return practiceQuestionMapper.selectList(new LambdaQueryWrapper<PracticeQuestion>()
                .eq(PracticeQuestion::getWeakPointId, weakPointId)
                .orderByAsc(PracticeQuestion::getId));
    }

    private long practiceRowCount(Long weakPointId) {
        return practiceQuestionMapper.selectCount(new LambdaQueryWrapper<PracticeQuestion>()
                .eq(PracticeQuestion::getWeakPointId, weakPointId));
    }

}
