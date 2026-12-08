package com.aiinterview.aiinterviewsystem.ai.provider;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;

/**
 * Mock Provider：{@link AiProvider} 的纯本地测试实现。
 * 不调用 Spring AI / ChatModel / HTTP 接口，根据 systemPrompt 识别 AI 场景并返回固定结构化响应，
 * 响应内容满足各场景 DTO 的字段与校验要求（场景 AI Service 可直接解析通过）。
 *
 * 场景识别依据为各场景 Prompt 常量中的稳定关键词（见 {@code AiPrompts} / {@code InterviewPrompts} /
 * {@code EvaluationPrompts} / {@code PracticePrompts}）：
 * 1. 练习生成（面试辅导教练）
 * 2. 报告评估（综合评分）——根据调用上下文回填 answerScores 的 messageId，
 *    保证与后端 EvaluationValidator 的"messageId 集合严格一致"校验兼容
 * 3. 回答分析（对当前问题的回答）
 * 4. 面试问题生成（下一个面试问题）——按上下文 targetSkill 生成题面，
 *    使"正文与目标技能一致"的出题门禁在 Mock 场景下可自然通过
 * 5. 题目技能一致性判定（题目技能一致性）——固定返回 CONSISTENT
 * 6. 简历解析（解析候选人简历）
 * 7. JD 解析（解析岗位 JD）
 *
 * Bean 注册：由 {@code AiProviderConfig} 按 ai.provider=mock 条件装配（非缺省值，
 * 生产环境不会默认启用）；测试/演示环境通过配置显式选择，
 * 无需 DeepSeek API Key、网络请求与外部模型服务。
 *
 * 统一结果语义：返回的 {@link AiCallResult} 中 provider 恒为 mock，
 * model 与三项 Token 均为 null——Mock 不调用真实模型，无可信元数据，不伪造模型名或 Token 消耗。
 */
public class MockAiProvider implements AiProvider {

    /** Provider 标识（写入调用日志 provider 字段的值） */
    private static final String PROVIDER_NAME = "mock";

    /** 展示用模型名固定为 mock：Mock 无真实模型，用 Provider 标识占位，不伪造真实模型名 */
    private static final String REQUEST_MODEL = "mock";

    private static final String UNKNOWN_SCENARIO_MESSAGE = "Mock Provider 无法识别 AI 调用场景";

    private static final String PRACTICE_KEYWORD = "面试辅导教练";

    private static final String EVALUATION_KEYWORD = "综合评分";

    private static final String ANSWER_ANALYSIS_KEYWORD = "对当前问题的回答";

    private static final String QUESTION_GENERATION_KEYWORD = "下一个面试问题";

    private static final String QUESTION_CONSISTENCY_KEYWORD = "题目技能一致性";

    private static final String RESUME_ANALYSIS_KEYWORD = "解析候选人简历";

    private static final String JD_ANALYSIS_KEYWORD = "解析岗位 JD";

    /**
     * 五维度评分键（与 ComprehensiveEvaluationResult.DimensionScores 一致）。
     */
    private static final String[] DIMENSION_KEYS = {
            "technicalDepth", "problemSolving", "projectAuthenticity", "communication", "jdFit"};

    /**
     * JD 解析固定响应（满足 JdAnalysisResult 字段与校验）。
     *
     * <p>重要程度约定：high 技能只有 Java，使 Mock 全流程在 3 轮内正常闭环。
     * （第一组封版时这里是为了绕开"固定脚本永远不主动切换技能、多 high 技能会跑到 20 次上限"的缺陷；
     * 第二组追问治理已建立后端强制切换，多 high 技能场景也不会再耗尽 20 轮，
     * 但演示脚本仍保持单一 high 技能，减少 AI 调用次数。）
     */
    private static final String JD_ANALYSIS_RESPONSE = """
            {
              "position": "Java后端开发工程师",
              "positionLevel": "中级",
              "skills": [
                {"name": "Java", "importance": "高"},
                {"name": "Spring Boot", "importance": "中"},
                {"name": "MySQL", "importance": "中"}
              ],
              "requirements": ["3年以上Java开发经验", "熟悉分布式系统"],
              "testDirections": ["Java集合与并发原理", "Spring Boot自动装配机制"]
            }
            """;

    /**
     * 简历解析固定响应（满足 ResumeAnalysisResult 字段与校验）。
     */
    private static final String RESUME_ANALYSIS_RESPONSE = """
            {
              "summary": "5年后端开发经验的Java工程师，熟悉分布式系统",
              "skills": ["Java", "Spring Boot", "MySQL", "Redis"],
              "experiences": [
                {"company": "某科技公司", "position": "高级后端工程师", "duration": "2022-2025", "description": "负责订单系统开发"}
              ],
              "projects": [
                {"name": "订单系统重构", "description": "重构核心订单链路", "responsibilities": ["设计分库分表方案"], "techStack": ["Java", "MySQL"], "highlights": ["QPS提升3倍"]}
              ],
              "evidence": [
                {"skill": "Java", "detail": "主导订单系统重构，QPS提升3倍"}
              ]
            }
            """;

    /**
     * 面试问题生成固定响应（满足 QuestionGenerationResult 字段与校验）。
     * currentSkill 由后端约束强制修正为目标技能，此处值仅需合法。
     * 仅作为"上下文缺少 targetSkill"时的回退脚本；正常路径按 targetSkill 动态生成题面
     * （见 {@link #buildQuestionResponse(String)}），否则题面与目标技能不一致会被出题门禁拒绝。
     */
    private static final String QUESTION_GENERATION_RESPONSE = """
            {
              "currentSkill": "Java",
              "capabilityLevel": "L3",
              "question": "请介绍你项目中Java并发的实际使用场景，说明具体实现与遇到的问题。",
              "questionType": "PROJECT",
              "reason": "从项目实践切入考察"
            }
            """;

    /**
     * 回答分析固定响应（满足 AnswerAnalysisResult 字段与校验）。
     *
     * <p>建议动作固定为 END：配合后端结束规则（有效回答 ≥ 3 且 high 技能全覆盖才放行）
     * 形成确定的"前两轮保底追问 → 覆盖完成后结束"流程，支持 Mock 驱动完整面试闭环到报告生成。
     *
     * <p>currentSkill 不能写死：第二组追问治理会在追问额度用尽时强制切换技能，
     * 若这里固定返回 Java，切到其他技能的题目会因"分析对象与题目技能不一致"被后端拒绝，
     * 演示流程会卡死。因此按调用上下文里的 currentSkill 回填。
     */
    private JsonNode buildAnalysisResponse(String userContent) {
        ObjectNode root = jsonMapper.createObjectNode();
        root.put("currentSkill", readCurrentSkill(userContent));
        root.put("capabilityLevel", "L2");
        root.put("answerSummary", "回答完整，覆盖了核心概念与实现细节");
        root.putArray("evidence").add("结合项目说明了具体实现");
        root.put("evidenceSufficiency", "SUFFICIENT");
        root.putArray("strengths").add("思路清晰");
        root.putArray("gaps");
        root.put("suggestedNextAction", "END");
        root.putNull("followUpDirection");
        root.putNull("nextSkill");
        root.putNull("nextLevel");
        return root;
    }

    /**
     * 从分析上下文中读取当前考察技能；缺失时回退到固定技能名（老行为，保证最小兼容）。
     */
    private String readCurrentSkill(String userContent) {
        if (userContent == null || userContent.isBlank()) {
            return "Java";
        }
        try {
            String skill = jsonMapper.readTree(userContent).path("currentSkill").asText("");
            return skill.isBlank() ? "Java" : skill;
        } catch (Exception e) {
            return "Java";
        }
    }

    /**
     * 练习生成固定响应（满足 PracticeQuestionsResult 字段与校验：恰好概念/原理/场景各一题）。
     */
    private static final String PRACTICE_RESPONSE = """
            {
              "questions": [
                {
                  "questionType": "CONCEPT",
                  "title": "Java内存模型核心概念",
                  "questionContent": "请解释Java内存模型的可见性、有序性与原子性。",
                  "trainingGoal": "掌握JMM核心概念",
                  "referenceAnswerPoints": ["happens-before", "volatile语义"]
                },
                {
                  "questionType": "PRINCIPLE",
                  "title": "volatile实现原理",
                  "questionContent": "volatile如何保证可见性与有序性？",
                  "trainingGoal": "理解volatile原理",
                  "referenceAnswerPoints": ["内存屏障", "MESI协议"]
                },
                {
                  "questionType": "SCENARIO",
                  "title": "并发扣减库存场景",
                  "questionContent": "高并发下扣减库存如何避免超卖？给出方案并说明理由。",
                  "trainingGoal": "场景化应用",
                  "referenceAnswerPoints": ["乐观锁", "分布式锁"]
                }
              ]
            }
            """;

    private final JsonMapper jsonMapper;

    public MockAiProvider(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public AiCallResult callForJson(String systemPrompt, String userContent) {
        if (systemPrompt == null) {
            throw new AiServiceException(AiErrorType.PROVIDER_CONFIG, UNKNOWN_SCENARIO_MESSAGE)
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        }
        // 各关键词均取自对应场景 Prompt 常量的稳定表述，互不重叠
        if (systemPrompt.contains(PRACTICE_KEYWORD)) {
            return AiCallResult.of(parse(PRACTICE_RESPONSE), PROVIDER_NAME, REQUEST_MODEL);
        }
        if (systemPrompt.contains(EVALUATION_KEYWORD)) {
            return AiCallResult.of(buildEvaluationResponse(userContent), PROVIDER_NAME, REQUEST_MODEL);
        }
        if (systemPrompt.contains(ANSWER_ANALYSIS_KEYWORD)) {
            return AiCallResult.of(buildAnalysisResponse(userContent), PROVIDER_NAME, REQUEST_MODEL);
        }
        if (systemPrompt.contains(QUESTION_CONSISTENCY_KEYWORD)) {
            return AiCallResult.of(buildConsistencyResponse(), PROVIDER_NAME, REQUEST_MODEL);
        }
        if (systemPrompt.contains(QUESTION_GENERATION_KEYWORD)) {
            return AiCallResult.of(buildQuestionResponse(userContent), PROVIDER_NAME, REQUEST_MODEL);
        }
        if (systemPrompt.contains(RESUME_ANALYSIS_KEYWORD)) {
            return AiCallResult.of(parse(RESUME_ANALYSIS_RESPONSE), PROVIDER_NAME, REQUEST_MODEL);
        }
        if (systemPrompt.contains(JD_ANALYSIS_KEYWORD)) {
            return AiCallResult.of(parse(JD_ANALYSIS_RESPONSE), PROVIDER_NAME, REQUEST_MODEL);
        }
        throw new AiServiceException(AiErrorType.PROVIDER_CONFIG, UNKNOWN_SCENARIO_MESSAGE)
                .withMetadata(PROVIDER_NAME, null, null, null, null);
    }

    @Override
    public String providerName() {
        return PROVIDER_NAME;
    }

    private JsonNode parse(String json) {
        try {
            return jsonMapper.readTree(json);
        } catch (Exception e) {
            throw new AiServiceException(AiErrorType.UNEXPECTED, "Mock固定响应无法解析为JSON", e)
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        }
    }

    /**
     * 组装问题生成响应：题面按上下文 targetSkill 生成，保证正文确实提到目标技能
     * （出题门禁会校验正文，不只是标签）。
     *
     * <p>题面必须<b>逐轮不同</b>：第二组追问治理的重复门禁（R3）会拒绝与历史问题重复的题目，
     * 若 Mock 对同一技能永远返回同一段文字，第二次追问就会连撞两次重复门禁并被迫切换技能，
     * 演示流程既失真又可能在没有候选技能时受控失败。因此按上下文里的 questionIndex
     * 轮换考察角度，保证同一技能连续追问也能产出不同题目。
     *
     * <p>上下文缺失或无法解析 targetSkill 时回退到固定脚本（老行为，便于最小化调用方的兼容性）。
     */
    private JsonNode buildQuestionResponse(String userContent) {
        String targetSkill = readTargetSkill(userContent);
        if (targetSkill == null) {
            return parse(QUESTION_GENERATION_RESPONSE);
        }
        int questionIndex = readQuestionIndex(userContent);
        ObjectNode root = jsonMapper.createObjectNode();
        root.put("currentSkill", targetSkill);
        root.put("capabilityLevel", "L3");
        root.put("question", mockQuestionText(targetSkill, questionIndex));
        root.put("questionType", MOCK_QUESTION_TYPES[(questionIndex - 1) % MOCK_QUESTION_TYPES.length]);
        root.put("reason", "围绕目标技能从项目实践切入（Mock 第 " + questionIndex + " 题）");
        return root;
    }

    /** Mock 题面的考察角度轮换表：同一技能连续追问时依次取用，保证题面不重复。 */
    private static final String[] MOCK_QUESTION_TYPES = {"PROJECT", "SCENARIO", "PRINCIPLE"};

    private String mockQuestionText(String targetSkill, int questionIndex) {
        return switch ((questionIndex - 1) % MOCK_QUESTION_TYPES.length) {
            case 0 -> "请结合项目经历说明你对 " + targetSkill
                    + " 的实际使用场景与实现细节，并指出遇到的主要难点。";
            case 1 -> "线上出现与 " + targetSkill
                    + " 相关的性能问题，你会按什么顺序排查？请说明你的判断依据与最终取舍。";
            default -> "如果让你给团队做一次 " + targetSkill
                    + " 的技术分享，你会讲哪些核心原理与易踩的坑，为什么？";
        };
    }

    /**
     * 读取上下文中的题号（从 1 开始）；缺失或非法时按首题处理。
     */
    private int readQuestionIndex(String userContent) {
        if (userContent == null || userContent.isBlank()) {
            return 1;
        }
        try {
            int index = jsonMapper.readTree(userContent).path("questionIndex").asInt(1);
            return index <= 0 ? 1 : index;
        } catch (Exception e) {
            return 1;
        }
    }

    private String readTargetSkill(String userContent) {
        if (userContent == null || userContent.isBlank()) {
            return null;
        }
        try {
            String targetSkill = jsonMapper.readTree(userContent).path("targetSkill").asText("");
            return targetSkill.isBlank() ? null : targetSkill;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 一致性判定固定响应：Mock 的题面始终包含目标技能名，规则判定即可通过，
     * 此分支仅作为"规则无法判定"时的安全网，避免 Mock 场景因场景未识别而失败。
     */
    private JsonNode buildConsistencyResponse() {
        ObjectNode root = jsonMapper.createObjectNode();
        root.put("verdict", "CONSISTENT");
        root.put("reason", "Mock固定判定：题面围绕目标技能");
        return root;
    }

    /**
     * 组装综合评分固定响应：answerScores 的 messageId 严格回填调用上下文中的 answers 消息ID，
     * skillPerformance 回填上下文 JD 技能名，保证后端"messageId 集合一致 / 技能属于本场面试"校验通过。
     */
    private JsonNode buildEvaluationResponse(String userContent) {
        JsonNode context;
        try {
            context = jsonMapper.readTree(userContent);
        } catch (Exception e) {
            throw new AiServiceException(AiErrorType.UNEXPECTED, "Mock评估场景上下文无法解析为JSON", e)
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        }
        JsonNode answers = context.path("answers");
        if (!answers.isArray() || answers.isEmpty()) {
            throw new AiServiceException(AiErrorType.UNEXPECTED, "Mock评估场景需要上下文中的answers信息")
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        }

        ObjectNode root = jsonMapper.createObjectNode();

        ArrayNode answerScores = root.putArray("answerScores");
        for (JsonNode answer : answers) {
            ObjectNode item = answerScores.addObject();
            item.put("messageId", answer.path("messageId").asLong());
            item.put("score", new BigDecimal("7.0"));
            item.put("confidence", new BigDecimal("0.9"));
            item.put("reasoning", "Mock固定评分：基于回答中的证据");
            item.putArray("strengths").add("表达清晰");
            item.putArray("weaknesses");
            item.putArray("evidence").add("回答证据点");
        }

        ObjectNode dimensionScores = root.putObject("dimensionScores");
        for (String dimension : DIMENSION_KEYS) {
            ObjectNode dimensionItem = dimensionScores.putObject(dimension);
            dimensionItem.put("score", new BigDecimal("6.0"));
            dimensionItem.put("explanation", "Mock固定维度评分");
        }

        // 审计 F-05：项目真实性可核验性判定。Mock 必须给出合法值，否则会被后端策略
        // 按 INSUFFICIENT_MATERIAL 强制中性化为 5 分，导致原有 Mock 报告总分断言变化。
        root.put("projectVerifiability", "VERIFIABLE");

        ArrayNode skillPerformance = root.putArray("skillPerformance");
        for (JsonNode jdSkill : context.path("jdSkills")) {
            ObjectNode skillItem = skillPerformance.addObject();
            skillItem.put("skill", jdSkill.path("name").asText());
            skillItem.put("score", new BigDecimal("7.0"));
            skillItem.put("comment", "Mock固定技能表现");
        }

        ObjectNode jdMatch = root.putObject("jdMatch");
        jdMatch.put("score", new BigDecimal("6.0"));
        jdMatch.put("comment", "Mock固定JD匹配评价");

        root.put("overallComment", "Mock固定总体评价：候选人对核心技能有一定掌握，具备基本工程能力。");
        root.putArray("strengths").add("基础概念清楚");
        root.putArray("weaknesses").add("原理深度有待加强");
        root.putArray("suggestions").add("加强原理学习与场景实践");
        return root;
    }

}
