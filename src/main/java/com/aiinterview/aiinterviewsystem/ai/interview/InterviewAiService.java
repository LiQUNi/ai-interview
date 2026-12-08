package com.aiinterview.aiinterviewsystem.ai.interview;

import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnalysisPromptInput;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnswerAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionConsistencyResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionGenerationResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionPromptInput;
import com.aiinterview.aiinterviewsystem.ai.interview.prompt.InterviewPrompts;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 面试 AI 服务：问题生成与回答分析的结构化调用。
 * 只负责"格式正确"的校验；技能是否属于 JD 等业务约束由面试编排层校验。
 * 返回 {@link AiResult}（业务结果 + 调用元数据），供业务层记录调用日志；
 * 结构校验失败抛 {@code STRUCTURE_INVALID} 并携带已获取的调用元数据。
 */
@Service
public class InterviewAiService {

    private final AiProvider aiProvider;

    private final JsonMapper jsonMapper;

    private final Validator validator;

    public InterviewAiService(AiProvider aiProvider,
                              JsonMapper jsonMapper,
                              Validator validator) {
        this.aiProvider = aiProvider;
        this.jsonMapper = jsonMapper;
        this.validator = validator;
    }

    public AiResult<QuestionGenerationResult> generateQuestion(QuestionPromptInput input) {
        String userContent = toJson(input, "问题生成上下文");
        AiCallResult call = aiProvider.callForJson(InterviewPrompts.QUESTION_GENERATION_SYSTEM, userContent,
                AiRequestOptions.of(AiScene.QUESTION_GENERATION));
        QuestionGenerationResult result = convert(call, QuestionGenerationResult.class, "问题生成结果");
        normalizeQuestionType(result);
        validate(result, "问题生成", call);
        return AiResult.of(result, call);
    }

    public AiResult<AnswerAnalysisResult> analyzeAnswer(AnalysisPromptInput input) {
        String userContent = toJson(input, "回答分析上下文");
        AiCallResult call = aiProvider.callForJson(InterviewPrompts.ANSWER_ANALYSIS_SYSTEM, userContent,
                AiRequestOptions.of(AiScene.ANSWER_ANALYSIS));
        AnswerAnalysisResult result = convert(call, AnswerAnalysisResult.class, "回答分析结果");
        normalizeAnalysisEnumValues(result);
        validate(result, "回答分析", call);
        normalize(result);
        return AiResult.of(result, call);
    }

    /**
     * 题目正文与目标技能一致性判定（决策 D-05 的 AI 兜底路径）。
     *
     * <p>只在规则无法判定（正文未出现任何 JD 技能名）时由编排层调用；
     * 规则能判定的场景不消耗模型调用。返回三态之一，未知取值按结构非法拒绝。
     *
     * @param targetSkill 后端指定的目标技能
     * @param question    题目正文（不含 skill 标签——标签由后端强制设置，不能作为一致性的证据）
     */
    public AiResult<QuestionConsistencyResult> checkQuestionConsistency(String targetSkill, String question) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("targetSkill", targetSkill);
        input.put("question", question);
        String userContent = toJson(input, "题目一致性判定上下文");
        AiCallResult call = aiProvider.callForJson(
                InterviewPrompts.QUESTION_SKILL_CONSISTENCY_SYSTEM, userContent,
                AiRequestOptions.of(AiScene.QUESTION_CONSISTENCY));
        QuestionConsistencyResult result = convert(call, QuestionConsistencyResult.class, "题目一致性判定结果");
        normalizeConsistencyVerdict(result);
        validate(result, "题目一致性判定", call);
        return AiResult.of(result, call);
    }

    private String toJson(Object input, String label) {
        try {
            return jsonMapper.writeValueAsString(input);
        } catch (Exception e) {
            throw new AiServiceException(label + "序列化失败", e);
        }
    }

    private <T> T convert(AiCallResult call, Class<T> type, String label) {
        try {
            T result = jsonMapper.treeToValue(call.getContent(), type);
            if (result == null) {
                throw structureInvalid("AI" + label + "无法解析", null, call);
            }
            return result;
        } catch (AiServiceException e) {
            throw e;
        } catch (Exception e) {
            throw structureInvalid("AI" + label + "无法解析为结构化数据", e, call);
        }
    }

    private void validate(Object result, String label, AiCallResult call) {
        Set<ConstraintViolation<Object>> violations = validator.validate(result);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                    .map(ConstraintViolation::getMessage)
                    .findFirst()
                    .orElse("未知原因");
            throw structureInvalid("AI" + label + "缺少必要字段：" + message, null, call);
        }
    }

    private AiServiceException structureInvalid(String message, Throwable cause, AiCallResult call) {
        return new AiServiceException(AiErrorType.STRUCTURE_INVALID, message, cause)
                .withMetadata(call.getProvider(), call.getModel(), call.getPromptTokens(),
                        call.getCompletionTokens(), call.getTotalTokens());
    }

    /**
     * questionType 契约枚举（与 QuestionGenerationResult 的 @Pattern 一致）。
     */
    private static final Set<String> QUESTION_TYPES =
            Set.of("CONCEPT", "PRINCIPLE", "PROJECT", "SCENARIO", "DEPTH");

    /**
     * 明确的中文别名 → 契约枚举（与 Prompt 中的中文描述一一对应）。
     */
    private static final Map<String, String> QUESTION_TYPE_ALIASES = Map.ofEntries(
            Map.entry("概念", "CONCEPT"),
            Map.entry("原理", "PRINCIPLE"),
            Map.entry("项目", "PROJECT"),
            Map.entry("项目实践", "PROJECT"),
            Map.entry("场景", "SCENARIO"),
            Map.entry("场景解决", "SCENARIO"),
            Map.entry("深度", "DEPTH"),
            Map.entry("深度高阶", "DEPTH"));

    /**
     * 回答分析路径的三个契约枚举（与 AnswerAnalysisResult 的 @Pattern 一致）。
     */
    private static final Set<String> CAPABILITY_LEVELS = Set.of("L1", "L2", "L3", "L4", "L5");

    private static final Set<String> EVIDENCE_SUFFICIENCIES =
            Set.of("INSUFFICIENT", "PARTIAL", "SUFFICIENT");

    private static final Set<String> NEXT_ACTIONS = Set.of("FOLLOW_UP", "SWITCH", "END");

    /**
     * 回答分析枚举的中文别名（与 Prompt 判断标准第 7 条及前端展示词汇一致）。
     */
    private static final Map<String, String> CAPABILITY_LEVEL_ALIASES = Map.ofEntries(
            Map.entry("概念", "L1"),
            Map.entry("原理", "L2"),
            Map.entry("项目", "L3"),
            Map.entry("项目实践", "L3"),
            Map.entry("场景", "L4"),
            Map.entry("场景解决", "L4"),
            Map.entry("深度", "L5"),
            Map.entry("深度高阶", "L5"));

    private static final Map<String, String> EVIDENCE_SUFFICIENCY_ALIASES = Map.ofEntries(
            Map.entry("证据不足", "INSUFFICIENT"),
            Map.entry("不足", "INSUFFICIENT"),
            Map.entry("部分", "PARTIAL"),
            Map.entry("部分充分", "PARTIAL"),
            Map.entry("证据部分充分", "PARTIAL"),
            Map.entry("充分", "SUFFICIENT"),
            Map.entry("证据充分", "SUFFICIENT"));

    private static final Map<String, String> NEXT_ACTION_ALIASES = Map.ofEntries(
            Map.entry("继续追问", "FOLLOW_UP"),
            Map.entry("追问", "FOLLOW_UP"),
            Map.entry("切换", "SWITCH"),
            Map.entry("切换技能", "SWITCH"),
            Map.entry("结束", "END"),
            Map.entry("结束面试", "END"));

    /**
     * 问题生成结果的 questionType 精确归一化。
     */
    private void normalizeQuestionType(QuestionGenerationResult result) {
        result.setQuestionType(normalizeQuestionTypeValue(result.getQuestionType()));
    }

    private String normalizeQuestionTypeValue(String raw) {
        return normalizeEnumValue(raw, QUESTION_TYPES, QUESTION_TYPE_ALIASES);
    }

    /**
     * 回答分析结果的枚举字段归一化（在 Bean Validation 之前执行）：
     * capabilityLevel / evidenceSufficiency / suggestedNextAction。
     */
    private void normalizeAnalysisEnumValues(AnswerAnalysisResult result) {
        result.setCapabilityLevel(
                normalizeEnumValue(result.getCapabilityLevel(), CAPABILITY_LEVELS, CAPABILITY_LEVEL_ALIASES));
        result.setEvidenceSufficiency(
                normalizeEnumValue(result.getEvidenceSufficiency(), EVIDENCE_SUFFICIENCIES, EVIDENCE_SUFFICIENCY_ALIASES));
        result.setSuggestedNextAction(
                normalizeEnumValue(result.getSuggestedNextAction(), NEXT_ACTIONS, NEXT_ACTION_ALIASES));
    }

    /**
     * 枚举值确定性归一化，规则如下：
     * 1. null / 空白 → 保留原值，由 @NotBlank 拒绝；
     * 2. 合法枚举（忽略大小写与首尾空格）→ 归一为大写枚举；
     * 3. 明确中文别名（全等匹配）→ 映射为对应枚举；
     * 4. 枚举 token + 与该 token 一致的中文后缀（如 L2原理、PROJECT项目实践）→ 取 token；
     * 5. 其余无法可靠识别的值 → 保留原值，由 @Pattern 继续拒绝。
     * 不做跨字段推断，不做宽泛的 contains / 无条件截取前缀匹配。
     */
    private String normalizeEnumValue(String raw, Set<String> tokens, Map<String, String> zhAliases) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return raw;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (tokens.contains(upper)) {
            return upper;
        }
        String alias = zhAliases.get(trimmed);
        if (alias != null) {
            return alias;
        }
        for (String token : tokens) {
            if (upper.startsWith(token)) {
                String suffix = trimmed.substring(token.length()).trim();
                if (token.equals(zhAliases.get(suffix))) {
                    return token;
                }
            }
        }
        return raw;
    }

    /**
     * 一致性判定三态（与 QuestionConsistencyResult 的 @Pattern 一致）。
     */
    private static final Set<String> CONSISTENCY_VERDICTS = Set.of("CONSISTENT", "INCONSISTENT", "UNDETERMINED");

    /**
     * verdict 精确归一化（在 Bean Validation 之前执行）：
     * 只接受大小写/首尾空白差异，不做同义词推断——无法识别时保留原值交给 @Pattern 拒绝，
     * 避免模型用自由文本表达"应该差不多"却被静默放行。
     */
    private void normalizeConsistencyVerdict(QuestionConsistencyResult result) {
        String raw = result.getVerdict();
        if (raw == null) {
            return;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (CONSISTENCY_VERDICTS.contains(normalized)) {
            result.setVerdict(normalized);
        }
    }

    /**
     * 回答分析结果的列表字段规范化 + 证据充分性确定性降级（审计 F-04）。
     *
     * <p>本方法必须在 {@link #validate} <b>之后</b>调用：此时 evidenceSufficiency 已被
     * {@code @NotBlank} + {@code @Pattern} 证明是三个合法值之一，降级只会在这三者之间改写，
     * 不会把"缺失"或"非法值"掩盖成 INSUFFICIENT。
     *
     * <p>evidence 规范化只做确定性文本处理：trim → 丢弃空白元素 → 完全重复去重（保留首次出现顺序）。
     * 不做关键词匹配、不做字符串相似度、不做 Embedding 相似度、不做语义真实性判断。
     */
    private void normalize(AnswerAnalysisResult result) {
        result.setEvidence(normalizeEvidence(result.getEvidence()));
        if (result.getStrengths() == null) {
            result.setStrengths(List.of());
        }
        if (result.getGaps() == null) {
            result.setGaps(List.of());
        }
        degradeSufficiencyWhenEvidenceEmpty(result);
    }

    /**
     * evidence 规范化：null / 缺失 / 空列表 → 空列表；其余逐项 strip、丢弃空白项、完全重复去重。
     * 去重只针对"strip 后完全相同的字符串"，含义相近但文字不同的证据不合并。
     *
     * <p>空白判定用 {@code strip()} + {@code isBlank()}（即 {@link Character#isWhitespace(char)} 语义），
     * 而不是 {@code trim()} + {@code isEmpty()}：中文模型输出里常见的全角空格 U+3000 属于
     * {@code isWhitespace} 但不属于 {@code trim()} 的裁剪范围（{@code trim()} 只裁剪 &lt;= U+0020）。
     * 若用 {@code trim()}，一条只含全角空格的"证据"会被当成非空证据，从而绕开 F-04 的降级规则。
     */
    private List<String> normalizeEvidence(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String item : raw) {
            if (item == null || item.isBlank()) {
                continue;
            }
            unique.add(item.strip());
        }
        return List.copyOf(unique);
    }

    /**
     * 证据充分性确定性降级（审计 F-04）：规范化后 evidence 为空时，无论模型原始输出是
     * SUFFICIENT / PARTIAL / INSUFFICIENT，一律降级为 INSUFFICIENT。
     *
     * <p>这里刻意<b>不抛异常</b>：空证据是"证据不足"这一业务事实，不是结构非法。
     * 拒绝整个分析请求会让用户无法继续面试，属于把可降级场景误判为致命错误。
     */
    private void degradeSufficiencyWhenEvidenceEmpty(AnswerAnalysisResult result) {
        List<String> evidence = result.getEvidence();
        if (evidence != null && !evidence.isEmpty()) {
            return;
        }
        result.setEvidenceSufficiency("INSUFFICIENT");
    }

}
