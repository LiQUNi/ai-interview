package com.aiinterview.aiinterviewsystem.service.evaluate;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.EvaluationRequestInput;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnswerAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionGenerationResult;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialCollection;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectMaterialCollector;
import com.aiinterview.aiinterviewsystem.service.interview.consistency.QuestionTextSkillMatcher;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * 评估上下文组装器：
 * 从会话消息中按 QUESTION → ANSWER → ANALYSIS 严格配对提取可评分记录，
 * 并组装 JD / 简历证据，生成综合评分 AI 的结构化输入。
 */
@Component
public class EvaluationAssembler {

    private final JsonMapper jsonMapper;

    private final SkillNameNormalizer skillNameNormalizer;

    /**
     * 项目材料收集器（审计 F-05）：与评分输入同一次组装产出材料与状态，禁止二次推导。
     */
    private final ProjectMaterialCollector projectMaterialCollector;

    public EvaluationAssembler(JsonMapper jsonMapper,
                               SkillNameNormalizer skillNameNormalizer,
                               ProjectMaterialCollector projectMaterialCollector) {
        this.jsonMapper = jsonMapper;
        this.skillNameNormalizer = skillNameNormalizer;
        this.projectMaterialCollector = projectMaterialCollector;
    }

    /**
     * 从消息列表提取可评分记录（严格结构校验）：
     * 消息必须是 (QUESTION ANSWER ANALYSIS)* 的序列，尾部允许存在一个未回答的 QUESTION。
     * 任何缺失分析、缺少回答、技能不一致等结构异常均抛出业务异常（拒绝评分）。
     */
    public List<ScoredAnswer> extractScoredAnswers(List<InterviewMessage> messages) {
        List<ScoredAnswer> scored = new ArrayList<>();
        int i = 0;
        while (i < messages.size()) {
            InterviewMessage question = messages.get(i);
            if (!"QUESTION".equals(question.getMessageType())) {
                throw new IllegalArgumentException(
                        "会话消息结构异常：第" + (i / 3 + 1) + "轮期望问题消息，实际为 " + question.getMessageType());
            }
            // 尾部未回答的问题（手动结束时）：不影响已完成的轮次
            if (i + 1 >= messages.size()) {
                break;
            }
            InterviewMessage answer = messages.get(i + 1);
            if (!"ANSWER".equals(answer.getMessageType())) {
                throw new IllegalArgumentException("会话消息结构异常：第" + (i / 3 + 1) + "轮问题后缺少回答记录");
            }
            if (i + 2 >= messages.size()) {
                throw new IllegalArgumentException("会话消息结构异常：第" + (i / 3 + 1) + "轮回答缺少对应分析记录");
            }
            InterviewMessage analysis = messages.get(i + 2);
            if (!"ANALYSIS".equals(analysis.getMessageType())) {
                throw new IllegalArgumentException("会话消息结构异常：第" + (i / 3 + 1) + "轮回答缺少对应分析记录");
            }
            // 后端验证该分析确实对应同一题：问题与分析必须属于同一技能身份
            // （按统一归一化 + 显式别名判定，不做 contains 模糊匹配）
            if (question.getSkill() != null && analysis.getSkill() != null
                    && !skillNameNormalizer.sameSkill(question.getSkill(), analysis.getSkill())) {
                throw new IllegalArgumentException("会话消息结构异常：第" + (i / 3 + 1) + "轮问题与分析技能不一致");
            }
            scored.add(buildScoredAnswer(question, answer, analysis));
            i += 3;
        }
        if (scored.isEmpty()) {
            throw new IllegalArgumentException("该会话没有可评分的回答记录");
        }
        return scored;
    }

    /**
     * 组装综合评分输入。
     *
     * <p>返回 {@link EvaluationAssembly}：模型可见的 {@code input} 与后端策略输入
     * {@code materialStatus} 由同一次收集产生，状态本身不进入评分 DTO。
     */
    public EvaluationAssembly buildEvaluationInput(List<ScoredAnswer> scoredAnswers,
                                                   JdAnalysisResult jdAnalysis,
                                                   ResumeAnalysisResult resumeAnalysis) {
        EvaluationRequestInput input = new EvaluationRequestInput();
        input.setPosition(jdAnalysis.getPosition());
        input.setJdSkills(jdAnalysis.getSkills().stream().map(item -> {
            EvaluationRequestInput.JdSkillRef ref = new EvaluationRequestInput.JdSkillRef();
            ref.setName(item.getName());
            ref.setImportance(item.getImportance());
            return ref;
        }).toList());
        input.setJdRequirements(jdAnalysis.getRequirements() == null
                ? List.of() : jdAnalysis.getRequirements());

        // 项目材料（审计 F-05）：规范化、排序、限数量、限长度与状态派生在同一次收集内完成
        ProjectMaterialCollection projectMaterials = projectMaterialCollector.collect(resumeAnalysis);
        input.setProjectMaterials(projectMaterials.materials());

        List<EvaluationRequestInput.AnswerItem> items = new ArrayList<>();
        for (ScoredAnswer scored : scoredAnswers) {
            EvaluationRequestInput.AnswerItem item = new EvaluationRequestInput.AnswerItem();
            item.setMessageId(scored.messageId());
            item.setSkill(scored.skill());
            item.setQuestionLevel(scored.questionLevel());
            item.setQuestionType(scored.questionType());
            item.setQuestion(scored.question());
            item.setAnswer(scored.answer());
            item.setAnswerSummary(scored.answerSummary());
            item.setCapabilityLevel(scored.capabilityLevel());
            item.setEvidenceSufficiency(scored.evidenceSufficiency());
            item.setEvidence(scored.evidence());
            item.setStrengths(scored.strengths());
            item.setGaps(scored.gaps());
            item.setJdSkillRequirement(resolveJdSkillRequirement(jdAnalysis, scored.skill()));
            item.setRelatedResumeEvidence(resolveResumeEvidence(resumeAnalysis, scored.skill()));
            items.add(item);
        }
        input.setAnswers(items);
        return new EvaluationAssembly(input, projectMaterials.status());
    }

    /**
     * 一条可评分回答（QUESTION/ANSWER/ANALYSIS 已配对）。
     */
    public record ScoredAnswer(
            Long messageId,
            String skill,
            String questionLevel,
            String questionType,
            String question,
            String answer,
            String answerSummary,
            String capabilityLevel,
            String evidenceSufficiency,
            List<String> evidence,
            List<String> strengths,
            List<String> gaps) {
    }

    private ScoredAnswer buildScoredAnswer(InterviewMessage question,
                                           InterviewMessage answer,
                                           InterviewMessage analysis) {
        AnswerAnalysisResult analysisResult = parseAnalysis(analysis);
        QuestionGenerationResult questionResult = parseQuestion(question);
        String skill = analysis.getSkill() != null ? analysis.getSkill()
                : analysisResult.getCurrentSkill() != null ? analysisResult.getCurrentSkill()
                : question.getSkill();
        return new ScoredAnswer(
                analysis.getId(),
                skill,
                question.getLevel(),
                questionResult == null ? null : questionResult.getQuestionType(),
                question.getContent(),
                answer.getContent(),
                analysis.getContent(),
                analysis.getLevel(),
                analysisResult == null ? null : analysisResult.getEvidenceSufficiency(),
                analysisResult == null ? List.of() : safeList(analysisResult.getEvidence()),
                analysisResult == null ? List.of() : safeList(analysisResult.getStrengths()),
                analysisResult == null ? List.of() : safeList(analysisResult.getGaps()));
    }

    private AnswerAnalysisResult parseAnalysis(InterviewMessage message) {
        if (message.getStructuredData() == null || message.getStructuredData().isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(message.getStructuredData(), AnswerAnalysisResult.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("分析消息结构化数据异常，无法评分", e);
        }
    }

    private QuestionGenerationResult parseQuestion(InterviewMessage message) {
        if (message.getStructuredData() == null || message.getStructuredData().isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(message.getStructuredData(), QuestionGenerationResult.class);
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> safeList(List<String> list) {
        return list == null ? List.of() : list;
    }

    /**
     * 当前技能的 JD 要求（技能级裁剪，审计 F-08）。
     *
     * <p>旧实现把<b>全部</b>岗位要求拼进每一道题的 {@code jdSkillRequirement}，
     * 使 MySQL 题能拿到 Java 要求、Java 题能拿到前端要求，单题评分因此被跨技能污染。
     * 现在复用分析阶段（审计 F-09）的同一套技能边界匹配口径
     * （{@link QuestionTextSkillMatcher#containsSkill}：技能身份归一化 + 显式别名 + ASCII 边界，
     * Java 不命中 JavaScript），只保留明确提到当前技能的条目。
     *
     * <p>无匹配时<b>留空</b>，绝不回退为全部岗位要求；联合要求整条保留，不拆分。
     */
    private String resolveJdSkillRequirement(JdAnalysisResult jdAnalysis, String skill) {
        String identity = skillNameNormalizer.identityOf(skill);
        String skillLine = jdAnalysis.getSkills().stream()
                .filter(item -> item != null && identity != null
                        && identity.equals(skillNameNormalizer.identityOf(item.getName())))
                .findFirst()
                .map(item -> "技能：" + item.getName() + "，JD重要程度：" + item.getImportance())
                .orElse("技能：" + skill);
        List<String> scopedRequirements = scopedRequirements(jdAnalysis, skill);
        String requirementsLine = scopedRequirements.isEmpty()
                ? ""
                : "岗位要求：" + String.join("；", scopedRequirements);
        return skillLine + (requirementsLine.isBlank() ? "" : "\n" + requirementsLine);
    }

    /**
     * 与当前技能相关的岗位要求条目：只保留明确提到该技能的条目（含显式别名写法）。
     * 联合要求（同时提到多个技能的整条要求）按整条保留，不拆分。
     */
    private List<String> scopedRequirements(JdAnalysisResult jdAnalysis, String skill) {
        if (jdAnalysis == null || skill == null || jdAnalysis.getRequirements() == null) {
            return List.of();
        }
        return jdAnalysis.getRequirements().stream()
                .filter(requirement -> requirement != null && !requirement.isBlank())
                .filter(requirement -> QuestionTextSkillMatcher.containsSkill(
                        requirement, skill, skillNameNormalizer))
                .toList();
    }

    private List<String> resolveResumeEvidence(ResumeAnalysisResult resumeAnalysis, String skill) {
        List<String> evidence = new ArrayList<>();
        if (skill == null) {
            return evidence;
        }
        if (resumeAnalysis.getEvidence() != null) {
            resumeAnalysis.getEvidence().stream()
                    .filter(e -> e != null && skillNameNormalizer.sameSkill(e.getSkill(), skill))
                    .forEach(e -> evidence.add("证据[" + e.getSkill() + "]：" + e.getDetail()));
        }
        if (resumeAnalysis.getProjects() != null) {
            resumeAnalysis.getProjects().stream()
                    .filter(p -> p != null && p.getTechStack() != null
                            && p.getTechStack().stream()
                            .anyMatch(t -> skillNameNormalizer.sameSkill(t, skill)))
                    .forEach(p -> {
                        StringBuilder sb = new StringBuilder("项目[").append(p.getName()).append("]");
                        if (p.getDescription() != null && !p.getDescription().isBlank()) {
                            sb.append("：").append(p.getDescription());
                        }
                        if (p.getHighlights() != null && !p.getHighlights().isEmpty()) {
                            sb.append("；亮点：").append(String.join("、", p.getHighlights()));
                        }
                        evidence.add(sb.toString());
                    });
        }
        return evidence;
    }

}
