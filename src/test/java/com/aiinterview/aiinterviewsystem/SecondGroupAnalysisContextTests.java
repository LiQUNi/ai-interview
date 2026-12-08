package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第二组 F-09 单题分析上下文隔离验收（E 层：真实 HTTP + 真实 Provider 调用链）。
 *
 * <p>断言对象是<b>实际发送给 AI 的序列化内容</b>（{@code FakeChatModel#getLastPromptText}），
 * 而不是"DTO 里删了个字段"——审计 F-09 的根因是数据层面把全局 JD 要求喂进了单题分析，
 * 只改 Prompt 措辞不解决问题。
 */
class SecondGroupAnalysisContextTests extends BaseFlowTest {

    private static final String JAVA_REQUIREMENT = "熟悉 Java 并发与 JVM 调优";
    private static final String MYSQL_REQUIREMENT = "了解 MySQL 索引与事务隔离级别";
    private static final String JAVA_EVIDENCE = "主导订单系统重构，QPS提升3倍";
    private static final String MYSQL_EVIDENCE = "负责分库分表方案设计";

    // ==================== 构造工具 ====================

    private void overrideJdAnalysis(String requirementsJson) {
        String json = """
                {"position":"Java后端开发工程师","positionLevel":"中级",
                 "skills":[{"name":"Java","importance":"高"},{"name":"MySQL","importance":"中"}],
                 "requirements":%s,"testDirections":["Java并发","MySQL索引优化"]}
                """.formatted(requirementsJson);
        JobDescriptionAnalysis analysis = new JobDescriptionAnalysis();
        analysis.setJobDescriptionVersionId(jdVersionId);
        analysis.setStatus(1);
        analysis.setAnalysisResult(json);
        analysis.setModelName("test-model");
        analysis.setCreateTime(LocalDateTime.now());
        analysis.setUpdateTime(LocalDateTime.now());
        jobDescriptionAnalysisMapper.insert(analysis);
    }

    private void overrideResumeAnalysis() {
        String json = """
                {"summary":"5年后端开发经验的Java工程师",
                 "skills":["Java","MySQL"],
                 "experiences":[],
                 "projects":[],
                 "evidence":[
                   {"skill":"Java","detail":"%s"},
                   {"skill":"MySQL","detail":"%s"}
                 ]}
                """.formatted(JAVA_EVIDENCE, MYSQL_EVIDENCE);
        ResumeAnalysis analysis = new ResumeAnalysis();
        analysis.setResumeId(resumeId);
        analysis.setStatus(1);
        analysis.setAnalysisResult(json);
        analysis.setModelName("test-model");
        analysis.setCreateTime(LocalDateTime.now());
        analysis.setUpdateTime(LocalDateTime.now());
        resumeAnalysisMapper.insert(analysis);
    }

    private void prepareJdWithBothSkills() {
        overrideJdAnalysis("[\"" + JAVA_REQUIREMENT + "\",\"" + MYSQL_REQUIREMENT + "\"]");
        overrideResumeAnalysis();
    }

    /**
     * 跑一轮"Java 题 → 回答"，返回分析阶段实际发送给 AI 的结构化输入（用户内容 JSON）。
     */
    private String runJavaRoundAndCapturePayload() throws Exception {
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3, ANALYSIS_FOLLOW_UP);
        String sessionId = createSession();
        startSession(sessionId);
        submitAnswer(sessionId, "我用线程池处理过批量任务，配置了核心线程数与拒绝策略。");
        return fakeChatModel.getLastUserContent();
    }

    private long countMessages(String sessionId, String type) {
        return interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, Long.valueOf(sessionId))
                        .eq(InterviewMessage::getMessageType, type));
    }

    // ==================== SG-F09-01 / 06：跨技能隔离 ====================

    @Test
    void sgF09_01_analysisPayloadCarriesOnlyCurrentSkillRequirement() throws Exception {
        prepareJdWithBothSkills();

        String prompt = runJavaRoundAndCapturePayload();

        assertTrue(prompt.contains(JAVA_REQUIREMENT),
                "当前技能（Java）的 JD 要求必须保留");
        assertFalse(prompt.contains(MYSQL_REQUIREMENT),
                "其他技能（MySQL）的 JD 要求不得进入当前回答分析");
        assertFalse(prompt.contains(MYSQL_EVIDENCE),
                "其他技能的简历证据不得进入当前回答分析");
        assertTrue(prompt.contains(JAVA_EVIDENCE), "当前技能的简历证据必须保留");
    }

    @Test
    void sgF09_06_analysisPayloadHasNoGlobalJdContext() throws Exception {
        prepareJdWithBothSkills();

        String prompt = runJavaRoundAndCapturePayload();

        assertFalse(prompt.contains("\"jdRequirements\""),
                "全局岗位要求字段必须从单题分析输入中彻底移除");
        assertFalse(prompt.contains("\"requirements\""),
                "分析输入不得携带 JD 的 requirements 数组");
        assertFalse(prompt.contains("\"testDirections\""),
                "分析输入不得携带完整 testDirections");
        assertFalse(prompt.contains("MySQL"), "分析输入中不应出现任何其他技能名");
    }

    // ==================== SG-F09-02：当前技能要求保留 ====================

    @Test
    void sgF09_02_requirementMatchingIsCaseInsensitiveAndKeepsAllMatches() throws Exception {
        overrideJdAnalysis("[\"熟悉 JAVA 并发模型\",\"" + JAVA_REQUIREMENT + "\",\"" + MYSQL_REQUIREMENT + "\"]");
        overrideResumeAnalysis();

        String prompt = runJavaRoundAndCapturePayload();

        assertTrue(prompt.contains("熟悉 JAVA 并发模型"), "大小写不同的同一技能要求必须保留");
        assertTrue(prompt.contains(JAVA_REQUIREMENT), "同一技能的多条要求必须全部保留");
        assertFalse(prompt.contains(MYSQL_REQUIREMENT), "其他技能要求不得混入");
    }

    @Test
    void sgF09_02_skillWithoutRequirementDoesNotBorrowOthers() throws Exception {
        // JD 只给 MySQL 写要求，Java 没有任何对应要求 → 不得拿 MySQL 的要求补齐
        overrideJdAnalysis("[\"" + MYSQL_REQUIREMENT + "\"]");
        overrideResumeAnalysis();

        String prompt = runJavaRoundAndCapturePayload();

        assertFalse(prompt.contains("岗位要求"), "当前技能没有要求时不得拼接其他技能要求：" + prompt);
        assertTrue(prompt.contains("技能：Java"), "技能行仍必须保留");
    }

    // ==================== SG-F09-03：技能身份校验仍然生效 ====================

    @Test
    void sgF09_03_analysisReturningOtherSkillIsRejected() throws Exception {
        prepareJdWithBothSkills();
        String mismatched = """
                {"currentSkill":"MySQL","capabilityLevel":"L2","answerSummary":"回答摘要","evidence":[],"evidenceSufficiency":"SUFFICIENT","strengths":[],"gaps":[],"suggestedNextAction":"FOLLOW_UP","followUpDirection":"追问细节","nextSkill":null,"nextLevel":null}
                """;
        fakeChatModel.enqueueResponses(QUESTION_JAVA_L3, mismatched);
        String sessionId = createSession();
        startSession(sessionId);

        String body = jsonMapper.writeValueAsString(Map.of("content", "我的回答"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/answers"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        assertEquals(0, countMessages(sessionId, "ANSWER"), "技能不一致必须零写入");
        assertEquals(0, countMessages(sessionId, "ANALYSIS"));
    }

    // ==================== SG-F09-05：当前问题意图 ====================

    @Test
    void sgF09_05_questionIntentCarriedIntoAnalysisPayload() throws Exception {
        prepareJdWithBothSkills();

        String prompt = runJavaRoundAndCapturePayload();

        assertTrue(prompt.contains("\"questionType\":\"PROJECT\""),
                "题目类型必须进入分析上下文：" + prompt);
        assertTrue(prompt.contains("\"questionIntent\":\"从简历项目切入\""),
                "出题理由（考察意图）必须进入分析上下文：" + prompt);
    }

}
