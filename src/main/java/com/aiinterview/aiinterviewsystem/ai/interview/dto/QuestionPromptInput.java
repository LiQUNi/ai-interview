package com.aiinterview.aiinterviewsystem.ai.interview.dto;

import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import lombok.Data;

import java.util.List;

/**
 * 问题生成 Prompt 的结构化输入（由面试上下文组装器构建）。
 *
 * <p>除 JD / 简历等静态资料外，本输入必须携带<b>真实持久化的会话历史</b>（审计 F-01）：
 * 已问过的问题、当前技能的问题、已用过的追问方向、连续与累计追问次数。
 * 只给"最近一道问题"或只在 Prompt 里写"不要重复"是不够的——模型需要可核对的事实。
 */
@Data
public class QuestionPromptInput {

    /**
     * JD 结构化分析（"考什么"的来源）
     */
    private JdAnalysisResult jdAnalysis;

    /**
     * 简历结构化分析（"从哪里切入、如何验证"）
     */
    private ResumeAnalysisResult resumeAnalysis;

    /**
     * 后端指定的目标技能（必须属于 JD 技能集合）
     */
    private String targetSkill;

    /**
     * 后端建议的起始层级（仅参考，AI 可根据简历证据调整）
     */
    private String suggestedLevel;

    /**
     * 追问方向（追问出题时提供）
     */
    private String followUpDirection;

    /**
     * 上一轮回答分析摘要（追问 / 切换出题时提供）
     */
    private String previousAnswerSummary;

    /**
     * 已考察过的技能（避免重复考察）
     */
    private List<String> analyzedSkills;

    /**
     * 简历中与目标技能相关的可验证证据（用于切入与真实性验证）
     */
    private List<String> relatedResumeEvidence;

    /**
     * 本场面试已经提出过的问题正文（按时间顺序，来自已持久化记录）
     */
    private List<String> askedQuestions;

    /**
     * 当前目标技能已经提出过的问题正文（按时间顺序）
     */
    private List<String> skillAskedQuestions;

    /**
     * 当前目标技能已经使用过的追问方向（按时间顺序）
     */
    private List<String> usedFollowUpDirections;

    /**
     * 当前目标技能在问题序列尾部连续出现的问题数（含最后一道）
     */
    private int consecutiveQuestionCount;

    /**
     * 当前目标技能的累计追问次数（初始问题不计入，切换离开再回来不重置）
     */
    private int cumulativeFollowUpCount;

    /**
     * 当前目标技能的追问额度是否已用尽（连续或累计任一达上限即为 true）
     */
    private boolean followUpQuotaExhausted;

    /**
     * 本次是否为追问（false 表示该技能的初始问题或切换后的首个问题）
     */
    private boolean followUp;

    /**
     * 即将生成的问题在本场面试中的序号（从 1 开始）
     */
    private int questionIndex;

}
