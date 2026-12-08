package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.EvaluationRequestInput;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ProjectMaterial;
import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
import com.aiinterview.aiinterviewsystem.service.evaluate.EvaluationAssembler;
import com.aiinterview.aiinterviewsystem.service.evaluate.EvaluationAssembly;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectAuthenticityPolicy;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialStatus;
import com.aiinterview.aiinterviewsystem.support.BaseFlowTest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 项目真实性治理的报告集成测试（审计 F-05）。
 *
 * <p>覆盖：材料状态经 {@link EvaluationAssembly} 跨异步/同步执行链路传递、状态不进入模型可见 DTO、
 * 无材料时中性 5 分占位并整体替换 explanation、verdict 与分数/标签自相矛盾时进入既有失败与重试链路、
 * 五维权重与总分算法不变。
 */
class ThirdGroupProjectAuthenticityApiTests extends BaseFlowTest {

    /** 只有项目名称、没有 description/highlights/responsibilities 的简历 → NO_MATERIAL */
    private static final String NO_MATERIAL_RESUME_JSON = """
            {
              "summary": "5年后端开发经验的Java工程师",
              "skills": ["Java", "MySQL"],
              "experiences": [{"company": "某公司", "position": "后端工程师", "duration": "2021-2025", "description": "订单系统开发"}],
              "projects": [{"name": "订单系统重构", "techStack": ["Java", "MySQL"]}],
              "evidence": [{"skill": "Java", "detail": "主导订单系统重构"}]
            }
            """;

    @Autowired
    private ResumeAnalysisMapper resumeAnalysisMapper;

    @Autowired
    private AnswerScoreMapper answerScoreMapper;

    @Autowired
    private SessionSummaryMapper sessionSummaryMapper;

    @Autowired
    private EvaluationAssembler evaluationAssembler;

    // ==================== 保留路径 ====================

    @Test
    @DisplayName("有材料 + VERIFIABLE + 6.0 → 保留模型判断，总分与五维权重不变")
    void hasMaterialVerifiable_keepsAuthenticityScore() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationJson(ids, new BigDecimal("6.0"), "VERIFIABLE", "与简历项目材料一致"));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                .andExpect(jsonPath("$.data.report.totalScore").value(6.0))
                .andExpect(jsonPath("$.data.report.dimensionScores[2].dimension").value("projectAuthenticity"))
                .andExpect(jsonPath("$.data.report.dimensionScores[2].score").value(6.0))
                .andExpect(jsonPath("$.data.report.dimensionScores[2].explanation").value("与简历项目材料一致"));
    }

    // ==================== 中性化路径 ====================

    @Test
    @DisplayName("简历只有项目名称（NO_MATERIAL）+ VERIFIABLE → 中性 5.0，explanation 整体替换，总分按权重重算")
    void noMaterialResume_neutralizesProjectAuthenticity() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        replaceResumeAnalysis(NO_MATERIAL_RESUME_JSON);
        // 其余四维 6.0，项目真实性 8.0 被强制中性为 5.0
        // → 6*0.30 + 6*0.25 + 5*0.20 + 6*0.10 + 6*0.15 = 5.80
        fakeChatModel.enqueueResponses(evaluationJson(ids, new BigDecimal("8.0"), "VERIFIABLE", "项目细节详实，真实性很高"));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                .andExpect(jsonPath("$.data.report.totalScore").value(5.8))
                .andExpect(jsonPath("$.data.report.dimensionScores[2].score").value(5.0))
                .andExpect(jsonPath("$.data.report.dimensionScores[2].explanation")
                        .value(ProjectAuthenticityPolicy.NEUTRAL_EXPLANATION))
                // 其余维度不受影响：中性化只作用于项目真实性
                .andExpect(jsonPath("$.data.report.dimensionScores[0].score").value(6.0))
                .andExpect(jsonPath("$.data.report.dimensionScores[1].score").value(6.0))
                .andExpect(jsonPath("$.data.report.dimensionScores[3].score").value(6.0))
                .andExpect(jsonPath("$.data.report.dimensionScores[4].score").value(6.0));
    }

    @Test
    @DisplayName("缺失 projectVerifiability（历史/旧模型输出）→ 按 INSUFFICIENT_MATERIAL 中性化")
    void missingVerdict_neutralized() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationJson(ids, new BigDecimal("7.5"), null, "真实性良好"));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                .andExpect(jsonPath("$.data.report.dimensionScores[2].score").value(5.0))
                .andExpect(jsonPath("$.data.report.dimensionScores[2].explanation")
                        .value(ProjectAuthenticityPolicy.NEUTRAL_EXPLANATION));
    }

    // ==================== 状态传递与模型可见性 ====================

    @Test
    @DisplayName("组装结果携带 materialStatus，但状态不进入模型可见的评分 JSON")
    void assemblyCarriesStatusButStatusNotSentToModel() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationJson(ids, new BigDecimal("6.0"), "VERIFIABLE", "一致"));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportStatus").value(2));

        String userContent = fakeChatModel.getLastUserContent();
        assertTrue(userContent.contains("projectMaterials"), "项目材料必须实际发送给模型：" + userContent);
        for (String forbidden : List.of("materialStatus", "projectMaterialStatus", "HAS_MATERIAL", "NO_MATERIAL")) {
            assertFalse(userContent.contains(forbidden),
                    "后端材料状态不得作为模型可见字段泄漏：" + forbidden);
        }
    }

    @Test
    @DisplayName("EvaluationAssembler 同一次组装同时产出 materials 与 status（status 不进 DTO）")
    void assemblyProducesMaterialsAndStatusTogether() {
        ResumeAnalysisResult resume = new ResumeAnalysisResult();
        resume.setSummary("s");
        resume.setSkills(List.of("Java"));
        ResumeAnalysisResult.ProjectItem withMaterial = new ResumeAnalysisResult.ProjectItem();
        withMaterial.setName("订单系统");
        withMaterial.setDescription("重构核心订单链路");
        withMaterial.setHighlights(List.of("QPS提升3倍"));
        ResumeAnalysisResult.ProjectItem withoutMaterial = new ResumeAnalysisResult.ProjectItem();
        withoutMaterial.setName("支付系统");
        resume.setProjects(List.of(withoutMaterial, withMaterial));

        com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult jd =
                new com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult();
        jd.setPosition("Java后端开发工程师");
        com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult.JdSkillItem skill =
                new com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult.JdSkillItem();
        skill.setName("Java");
        skill.setImportance("高");
        jd.setSkills(List.of(skill));
        jd.setRequirements(List.of("熟悉Java并发"));

        EvaluationAssembly assembly = evaluationAssembler.buildEvaluationInput(
                List.of(new EvaluationAssembler.ScoredAnswer(
                        1L, "Java", "L3", "PROJECT", "问题", "回答", "摘要", "L3", "SUFFICIENT",
                        List.of("证据"), List.of("亮点"), List.of("缺口"))),
                jd, resume);

        assertEquals(ProjectMaterialStatus.HAS_MATERIAL, assembly.materialStatus());
        assertEquals(2, assembly.input().getProjectMaterials().size());
        assertEquals("订单系统", assembly.input().getProjectMaterials().get(0).getName(),
                "材料优先排序：有材料的项目在前");
        assertTrue(assembly.input().getProjectMaterials().stream()
                .map(ProjectMaterial::getName).toList().contains("支付系统"));
    }

    // ==================== 失败与重试 ====================

    @Test
    @DisplayName("CONTRADICTION 缺少 [E1]/[E2] → BUSINESS_VALIDATION，失败零写入，可按既有机制重试成功")
    void contradictionWithoutTag_failsThenRetrySucceeds() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        // 有材料却给出"没有标签的矛盾结论" → 策略拒绝
        fakeChatModel.enqueueResponses(evaluationJson(ids, new BigDecimal("3.0"), "CONTRADICTION", "项目描述与回答不太一致"));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportStatus").value(3))
                .andExpect(jsonPath("$.data.reportErrorMessage").value("AI 评分结果未通过校验，请重试"));

        // 失败零写入：无评分、无报告
        assertEquals(0, answerScoreMapper.selectCount(new LambdaQueryWrapper<AnswerScore>()
                .eq(AnswerScore::getSessionId, Long.valueOf(sessionId))));
        assertEquals(0, sessionSummaryMapper.selectCount(new LambdaQueryWrapper<SessionSummary>()
                .eq(SessionSummary::getSessionId, Long.valueOf(sessionId))));

        // 按既有失败重试链路重新生成：这次给出带 [E1] 的合法矛盾结论
        fakeChatModel.enqueueResponses(evaluationJson(ids, new BigDecimal("3.0"), "CONTRADICTION",
                "[E1] 回答称主导分库分表，但简历项目职责只写了接口联调"));
        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportStatus").value(2))
                // 6*0.30 + 6*0.25 + 3*0.20 + 6*0.10 + 6*0.15 = 5.40
                .andExpect(jsonPath("$.data.report.totalScore").value(5.4))
                .andExpect(jsonPath("$.data.report.dimensionScores[2].score").value(3.0));
    }

    @Test
    @DisplayName("非法 projectVerifiability → STRUCTURE_INVALID（DTO @Pattern 拒绝），报告失败可重试")
    void illegalVerdict_rejectedAsStructureInvalid() throws Exception {
        String sessionId = runInterviewToEnd();
        List<Long> ids = analysisMessageIds(sessionId);
        fakeChatModel.enqueueResponses(evaluationJson(ids, new BigDecimal("6.0"), "TRUSTWORTHY", "真实"));

        mockMvc.perform(authorized(post("/interview-sessions/" + sessionId + "/report")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reportStatus").value(3))
                .andExpect(jsonPath("$.data.reportErrorMessage").value("AI 评分结果结构不完整，请重试"));
    }

    // ==================== 夹具 ====================

    private void replaceResumeAnalysis(String analysisJson) {
        ResumeAnalysis analysis = resumeAnalysisMapper.selectOne(new LambdaQueryWrapper<ResumeAnalysis>()
                .eq(ResumeAnalysis::getResumeId, resumeId)
                .orderByDesc(ResumeAnalysis::getId)
                .last("LIMIT 1"));
        analysis.setAnalysisResult(analysisJson);
        resumeAnalysisMapper.updateById(analysis);
    }

    /**
     * 完整合法的评分 JSON：四维固定 6.0，项目真实性由调用方指定；
     * verdict 为 null 时该字段整体省略（模拟旧模型输出）。
     */
    private String evaluationJson(List<Long> messageIds, BigDecimal authenticityScore,
                                  String verdict, String explanation) throws Exception {
        List<Map<String, Object>> answerScores = new ArrayList<>();
        for (Long id : messageIds) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", id);
            item.put("score", new BigDecimal("6.0"));
            item.put("confidence", new BigDecimal("0.9"));
            item.put("reasoning", "根据回答中的证据评分");
            item.put("strengths", List.of("表达清晰"));
            item.put("weaknesses", List.of("细节不足"));
            item.put("evidence", List.of("回答证据点"));
            answerScores.add(item);
        }
        Map<String, Object> dims = new LinkedHashMap<>();
        for (String key : List.of("technicalDepth", "problemSolving", "communication", "jdFit")) {
            Map<String, Object> dim = new LinkedHashMap<>();
            dim.put("score", new BigDecimal("6.0"));
            dim.put("explanation", "维度评分依据");
            dims.put(key, dim);
        }
        Map<String, Object> authenticity = new LinkedHashMap<>();
        authenticity.put("score", authenticityScore);
        authenticity.put("explanation", explanation);
        dims.put("projectAuthenticity", authenticity);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("answerScores", answerScores);
        root.put("dimensionScores", dims);
        if (verdict != null) {
            root.put("projectVerifiability", verdict);
        }
        root.put("skillPerformance", List.of());
        Map<String, Object> jdMatch = new LinkedHashMap<>();
        jdMatch.put("score", new BigDecimal("6.0"));
        jdMatch.put("comment", "整体与JD匹配");
        root.put("jdMatch", jdMatch);
        root.put("overallComment", "总体表现中等");
        root.put("strengths", List.of("基础概念清楚"));
        root.put("weaknesses", List.of("原理深度不足"));
        root.put("suggestions", List.of("加强原理学习"));
        return jsonMapper.writeValueAsString(root);
    }

}
