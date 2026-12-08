package com.aiinterview.aiinterviewsystem.service.interview;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnalysisPromptInput;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionPromptInput;
import com.aiinterview.aiinterviewsystem.service.interview.consistency.QuestionTextSkillMatcher;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpGovernor;
import com.aiinterview.aiinterviewsystem.service.interview.followup.QuestionHistory;
import com.aiinterview.aiinterviewsystem.service.interview.skill.ImportanceNormalizer;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillViews;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 面试上下文组装器：
 * 把 JD 分析、简历分析、当前技能、面试进展组装成 AI 的结构化输入。
 *
 * JD 决定"考什么"（技能集合与要求），简历决定"从哪里切入、如何验证"（证据）。
 *
 * 技能匹配一律走 {@link SkillNameNormalizer} 的统一身份判定（归一化 + 显式别名），
 * 禁止 contains / 大小写敏感 equals：Java ≠ JavaScript、Spring ≠ Spring Boot（审计 F-02 / F-07）。
 */
@Component
public class InterviewContextAssembler {

    private final SkillNameNormalizer skillNameNormalizer;

    private final ImportanceNormalizer importanceNormalizer;

    public InterviewContextAssembler(SkillNameNormalizer skillNameNormalizer,
                                     ImportanceNormalizer importanceNormalizer) {
        this.skillNameNormalizer = skillNameNormalizer;
        this.importanceNormalizer = importanceNormalizer;
    }

    /**
     * 组装问题生成上下文。
     *
     * <p>除静态资料外，必须把<b>真实持久化的会话历史</b>一并交给模型（审计 F-01）：
     * 已问过的问题、当前技能已问过的问题、已用过的追问方向、连续与累计追问次数。
     * 只在 Prompt 里写"不要重复"而没有数据，模型无法执行该约束。
     *
     * @param history  已持久化的问题历史（来自 {@code FollowUpGovernor.historyOf}）
     * @param followUp 本次是否为追问（false 表示初始问题或切换后的首个问题）
     */
    public QuestionPromptInput buildQuestionInput(JdAnalysisResult jdAnalysis,
                                                  ResumeAnalysisResult resumeAnalysis,
                                                  String targetSkill,
                                                  String suggestedLevel,
                                                  List<String> analyzedSkills,
                                                  String followUpDirection,
                                                  String previousAnswerSummary,
                                                  QuestionHistory history,
                                                  boolean followUp) {
        QuestionHistory effectiveHistory = history == null ? QuestionHistory.empty() : history;
        String identity = skillNameNormalizer.identityOf(targetSkill);

        QuestionPromptInput input = new QuestionPromptInput();
        input.setJdAnalysis(jdAnalysis);
        input.setResumeAnalysis(resumeAnalysis);
        input.setTargetSkill(targetSkill);
        input.setSuggestedLevel(suggestedLevel);
        input.setAnalyzedSkills(analyzedSkills);
        input.setFollowUpDirection(followUpDirection);
        input.setPreviousAnswerSummary(previousAnswerSummary);
        input.setRelatedResumeEvidence(resolveResumeEvidence(resumeAnalysis, targetSkill));

        input.setAskedQuestions(effectiveHistory.allQuestionTexts());
        input.setSkillAskedQuestions(effectiveHistory.questionsOf(identity).stream()
                .map(QuestionHistory.QuestionRecord::text)
                .toList());
        input.setUsedFollowUpDirections(effectiveHistory.directionsOf(identity));
        input.setConsecutiveQuestionCount(effectiveHistory.consecutiveCount(identity));
        input.setCumulativeFollowUpCount(effectiveHistory.followUpCount(identity));
        input.setFollowUpQuotaExhausted(
                effectiveHistory.consecutiveCount(identity) >= FollowUpGovernor.MAX_CONSECUTIVE_QUESTIONS_PER_SKILL
                        || effectiveHistory.followUpCount(identity) >= FollowUpGovernor.MAX_CUMULATIVE_FOLLOW_UPS_PER_SKILL);
        input.setFollowUp(followUp);
        input.setQuestionIndex(effectiveHistory.nextQuestionIndex());
        return input;
    }

    /**
     * 组装回答分析上下文。
     *
     * <p><b>上下文边界（审计 F-09）</b>：只携带当前问题、当前回答、当前技能的 JD 要求与简历证据。
     * 全局岗位要求、其他技能要求、其他题目内容一律不进入——数据层面不提供，而不是让模型"自行忽略"。
     *
     * @param questionType   当前问题类型（来自题目消息 structuredData，可空）
     * @param questionIntent 当前问题的出题理由 / 考察意图（来自题目消息 structuredData，可空）
     */
    public AnalysisPromptInput buildAnalysisInput(JdAnalysisResult jdAnalysis,
                                                  ResumeAnalysisResult resumeAnalysis,
                                                  String currentSkill,
                                                  String questionLevel,
                                                  String question,
                                                  String answer,
                                                  String questionType,
                                                  String questionIntent) {
        AnalysisPromptInput input = new AnalysisPromptInput();
        input.setCurrentSkill(currentSkill);
        input.setQuestionLevel(questionLevel);
        input.setQuestion(question);
        input.setAnswer(answer);
        input.setQuestionType(questionType);
        input.setQuestionIntent(questionIntent);
        input.setJdSkillRequirement(resolveJdSkillRequirement(jdAnalysis, currentSkill));
        input.setRelatedResumeEvidence(resolveResumeEvidence(resumeAnalysis, currentSkill));
        return input;
    }

    /**
     * JD 技能的权威视图（归一化 + 别名 + 去重 + 重要度归一），供覆盖统计与决策复用。
     */
    public List<JdSkillView> jdSkillViews(JdAnalysisResult jdAnalysis) {
        return JdSkillViews.from(jdAnalysis, skillNameNormalizer, importanceNormalizer);
    }

    /**
     * 后端选择首个考察技能：
     * JD 技能按重要程度排序，优先选择简历中有证据覆盖的技能（从简历切入），
     * 否则选择重要程度最高的技能。
     *
     * 简历覆盖判定必须按技能身份精确匹配：简历写 JavaScript 不等于覆盖 JD 的 Java。
     */
    public String selectInitialSkill(JdAnalysisResult jdAnalysis, ResumeAnalysisResult resumeAnalysis) {
        List<JdSkillView> views = jdSkillViews(jdAnalysis);
        if (views.isEmpty()) {
            return null;
        }
        List<String> orderedNames = JdSkillViews.orderedNamesByImportance(views);
        return orderedNames.stream()
                .filter(name -> isResumeCovered(resumeAnalysis, name))
                .findFirst()
                .orElse(orderedNames.get(0));
    }

    /**
     * 简历是否覆盖某技能（技能列表或简历证据任一命中即算覆盖）。
     *
     * 判定按统一技能身份精确进行：简历写 JavaScript 不构成对 JD 中 Java 的覆盖。
     */
    public boolean isResumeCovered(ResumeAnalysisResult resumeAnalysis, String skillName) {
        if (resumeAnalysis == null || skillName == null) {
            return false;
        }
        boolean coveredBySkills = resumeAnalysis.getSkills() != null
                && resumeAnalysis.getSkills().stream()
                .anyMatch(skill -> skillNameNormalizer.sameSkill(skill, skillName));
        if (coveredBySkills) {
            return true;
        }
        return resumeAnalysis.getEvidence() != null
                && resumeAnalysis.getEvidence().stream()
                .anyMatch(item -> item != null && skillNameNormalizer.sameSkill(item.getSkill(), skillName));
    }

    /**
     * JD 技能按重要程度降序（高3 > 中2 > 低1；未知值已降级为中；同级别保持 JD 原始顺序）。
     * 返回值为 JD 原始技能名称。
     */
    public List<String> jdSkillsByImportance(JdAnalysisResult jdAnalysis) {
        return JdSkillViews.orderedNamesByImportance(jdSkillViews(jdAnalysis));
    }

    /**
     * JD 中<b>当前技能</b>的要求：技能行 + 明确提到该技能的岗位要求条目。
     *
     * <p>审计 F-09：旧实现把<b>全部</b>岗位要求拼进来，导致 Java 题的分析能看到 MySQL 要求，
     * 直接污染技术正确性与 JD 匹配度判断。现在按技能身份做边界感知匹配
     * （{@link QuestionTextSkillMatcher#containsSkill}，与题目一致性判定同一套口径），
     * 只保留提到当前技能的条目；没有提到就留空，<b>不得</b>用其他技能的要求补齐。
     */
    private String resolveJdSkillRequirement(JdAnalysisResult jdAnalysis, String skill) {
        String identity = skillNameNormalizer.identityOf(skill);
        String skillLine = jdSkillViews(jdAnalysis).stream()
                .filter(view -> view.identity().equals(identity))
                .findFirst()
                .map(view -> "技能：" + view.originalName() + "，JD重要程度：" + view.importance().persistedValue())
                .orElse("技能：" + skill);
        List<String> scopedRequirements = scopedRequirements(jdAnalysis, skill);
        String requirementsLine = scopedRequirements.isEmpty()
                ? ""
                : "岗位要求：" + String.join("；", scopedRequirements);
        return skillLine + (requirementsLine.isBlank() ? "" : "\n" + requirementsLine);
    }

    /**
     * 与当前技能相关的岗位要求条目（只保留明确提到该技能的条目）。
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

    /**
     * 简历中与该技能相关的可验证证据：
     * evidence 中该技能的 detail + 项目中使用过该技能的项目亮点/描述。
     *
     * 匹配按技能身份精确进行（含显式别名），不做 contains 模糊推导。
     */
    private List<String> resolveResumeEvidence(ResumeAnalysisResult resumeAnalysis, String skill) {
        List<String> evidence = new ArrayList<>();
        if (resumeAnalysis == null || skill == null) {
            return evidence;
        }
        if (resumeAnalysis.getEvidence() != null) {
            resumeAnalysis.getEvidence().stream()
                    .filter(item -> item != null && skillNameNormalizer.sameSkill(item.getSkill(), skill))
                    .forEach(item -> evidence.add("证据[" + item.getSkill() + "]：" + item.getDetail()));
        }
        if (resumeAnalysis.getProjects() != null) {
            resumeAnalysis.getProjects().stream()
                    .filter(project -> project != null && project.getTechStack() != null
                            && project.getTechStack().stream()
                            .anyMatch(tech -> skillNameNormalizer.sameSkill(tech, skill)))
                    .forEach(project -> {
                        StringBuilder sb = new StringBuilder("项目[").append(project.getName()).append("]");
                        if (project.getDescription() != null && !project.getDescription().isBlank()) {
                            sb.append("：").append(project.getDescription());
                        }
                        if (project.getHighlights() != null && !project.getHighlights().isEmpty()) {
                            sb.append("；亮点：").append(String.join("、", project.getHighlights()));
                        }
                        evidence.add(sb.toString());
                    });
        }
        return evidence;
    }

}
