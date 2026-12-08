package com.aiinterview.aiinterviewsystem.service.interview.coverage;

import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.service.interview.consistency.QuestionConsistency;
import com.aiinterview.aiinterviewsystem.service.interview.consistency.QuestionTextSkillMatcher;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillViews;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 技能覆盖分析器：<b>面试结束判断与报告生成共用</b>的唯一覆盖计算实现（审计 F-02 / F-03）。
 *
 * 统计口径（已确认的业务规则）：
 * <ol>
 *   <li>面试的考察范围由 JD 决定，简历只作为背景上下文；</li>
 *   <li>只统计 JD 中 importance=高 的技能是否覆盖；</li>
 *   <li>一条 QUESTION → ANSWER → ANALYSIS 三元组必须同时满足下列条件才算"该技能已被考察"：
 *     <ul>
 *       <li>QUESTION / ANSWER / ANALYSIS 三条消息都存在且顺序配对；</li>
 *       <li>QUESTION 的技能属于 JD 合法技能；</li>
 *       <li>ANALYSIS 的技能与 QUESTION 的技能归一化后相同；</li>
 *       <li>QUESTION 正文通过技能一致性校验（规则判定为"不一致"的直接排除）。</li>
 *     </ul>
 *   </li>
 *   <li>尾部未回答的 QUESTION、缺少 ANALYSIS 的记录、技能身份不一致的记录一律跳过；</li>
 *   <li>INSUFFICIENT 的回答仍然计入覆盖（该技能已被考察），但不代表掌握，也不提升置信度；</li>
 *   <li><b>answer_score 不参与覆盖计算</b>：它在报告评分阶段才产生，面试过程中不一定存在。</li>
 * </ol>
 *
 * 关于正文一致性的补充说明：出题阶段已强制通过一致性门禁（规则可判定的必须一致，
 * 规则无法判定的必须经 AI 判定为一致才允许落库），因此本分析器对"规则无法判定"的题目
 * 按"已通过出题门禁"计入覆盖；规则能判定为不一致的题目则一律排除（防伪造）。
 */
@Component
public class CoverageAnalyzer {

    private static final String MESSAGE_TYPE_QUESTION = "QUESTION";

    private static final String MESSAGE_TYPE_ANSWER = "ANSWER";

    private static final String MESSAGE_TYPE_ANALYSIS = "ANALYSIS";

    private final SkillNameNormalizer skillNameNormalizer;

    public CoverageAnalyzer(SkillNameNormalizer skillNameNormalizer) {
        this.skillNameNormalizer = skillNameNormalizer;
    }

    /**
     * 分析会话消息的技能覆盖情况。
     *
     * @param messages 会话消息，必须按时间（id 升序）排列
     * @param jdSkills JD 技能视图（{@link JdSkillViews#from} 的产物）
     */
    public CoverageResult analyze(List<InterviewMessage> messages, List<JdSkillView> jdSkills) {
        List<JdSkillView> skills = jdSkills == null ? List.of() : jdSkills;
        List<InterviewMessage> ordered = messages == null ? List.of() : messages;

        List<String> requiredHigh = JdSkillViews.highSkillNames(skills);
        Set<String> coveredIdentities = new LinkedHashSet<>();
        int validAnswerCount = 0;

        // 已持久化的回答条数：每个成功提交的回答恰好一条 ANSWER 消息（独立统计，
        // 不因三元组结构异常而漏计，用于 20 次硬上限）
        int persistedAnswerCount = 0;
        for (InterviewMessage message : ordered) {
            if (message != null && MESSAGE_TYPE_ANSWER.equals(message.getMessageType())) {
                persistedAnswerCount++;
            }
        }

        int index = 0;
        while (index < ordered.size()) {
            InterviewMessage current = ordered.get(index);
            if (current == null || !MESSAGE_TYPE_QUESTION.equals(current.getMessageType())) {
                index++;
                continue;
            }
            // 尾部未回答的 QUESTION（手动结束场景）：不影响已完成的轮次
            if (index + 2 >= ordered.size()) {
                break;
            }
            InterviewMessage answer = ordered.get(index + 1);
            InterviewMessage analysis = ordered.get(index + 2);
            if (answer == null || !MESSAGE_TYPE_ANSWER.equals(answer.getMessageType())) {
                index++;
                continue;
            }
            if (analysis == null || !MESSAGE_TYPE_ANALYSIS.equals(analysis.getMessageType())) {
                // 缺少分析记录：该轮不构成有效三元组
                index += 2;
                continue;
            }
            if (isValidTriple(current, analysis, skills)) {
                validAnswerCount++;
                coveredIdentities.add(skillNameNormalizer.identityOf(current.getSkill()));
            }
            index += 3;
        }

        List<String> coveredHigh = new ArrayList<>();
        List<String> uncoveredHigh = new ArrayList<>();
        for (String highSkill : requiredHigh) {
            if (coveredIdentities.contains(skillNameNormalizer.identityOf(highSkill))) {
                coveredHigh.add(highSkill);
            } else {
                uncoveredHigh.add(highSkill);
            }
        }
        List<String> coveredSkills = skills.stream()
                .filter(view -> coveredIdentities.contains(view.identity()))
                .map(JdSkillView::originalName)
                .toList();

        return new CoverageResult(
                List.copyOf(requiredHigh),
                List.copyOf(coveredHigh),
                List.copyOf(uncoveredHigh),
                coveredSkills,
                validAnswerCount,
                persistedAnswerCount,
                uncoveredHigh.isEmpty());
    }

    /**
     * 三元组有效性校验（问题 → 回答 → 分析）。
     */
    private boolean isValidTriple(InterviewMessage question, InterviewMessage analysis,
                                  List<JdSkillView> jdSkills) {
        String questionSkill = question.getSkill();
        if (questionSkill == null || questionSkill.isBlank()) {
            return false;
        }
        String identity = skillNameNormalizer.identityOf(questionSkill);
        if (identity == null || JdSkillViews.findByIdentity(jdSkills, identity) == null) {
            // 题目技能不属于 JD 合法技能：不构成有效考察
            return false;
        }
        String analysisSkill = analysis.getSkill();
        if (analysisSkill == null || analysisSkill.isBlank()
                || !skillNameNormalizer.sameSkill(analysisSkill, questionSkill)) {
            // 分析对象与题目技能身份不一致：不能认定该技能已被考察
            return false;
        }
        QuestionConsistency consistency = QuestionTextSkillMatcher.ruleCheck(
                question.getContent(), questionSkill, jdSkills, skillNameNormalizer);
        // 规则能确定"正文考的是别的技能"时直接排除；规则无法判定时以出题门禁结果为准
        return consistency != QuestionConsistency.INCONSISTENT;
    }

}
