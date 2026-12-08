package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.interview.InterviewAiService;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.AnswerAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionConsistencyResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionGenerationResult;
import com.aiinterview.aiinterviewsystem.ai.interview.dto.QuestionPromptInput;
import com.aiinterview.aiinterviewsystem.dto.CreateInterviewSessionDTO;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import com.aiinterview.aiinterviewsystem.service.InterviewSessionService;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewContextAssembler;
import com.aiinterview.aiinterviewsystem.service.interview.EndRuleContext;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewDecision;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewDecisionMaker;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewStateMachine;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewStatus;
import com.aiinterview.aiinterviewsystem.service.interview.consistency.QuestionConsistency;
import com.aiinterview.aiinterviewsystem.service.interview.consistency.QuestionTextSkillMatcher;
import com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageAnalyzer;
import com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageResult;
import com.aiinterview.aiinterviewsystem.service.interview.followup.DuplicateVerdict;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpAssessment;
import com.aiinterview.aiinterviewsystem.service.interview.followup.FollowUpGovernor;
import com.aiinterview.aiinterviewsystem.service.interview.followup.QuestionHistory;
import com.aiinterview.aiinterviewsystem.service.interview.skill.JdSkillView;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillNameNormalizer;
import com.aiinterview.aiinterviewsystem.vo.InterviewMessageVO;
import com.aiinterview.aiinterviewsystem.vo.InterviewSessionVO;
import com.aiinterview.aiinterviewsystem.vo.SubmitAnswerResultVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 面试会话编排服务：面试闭环的核心。
 *
 * 职责边界：
 * - AI 只负责生成问题与分析回答（结构化建议）；
 * - 本服务负责状态机、技能范围约束（必须属于 JD）、消息持久化、状态迁移与数据一致性；
 * - AI 调用在数据库事务外执行，成功后单事务写入：状态 CAS 抢占（数据库行锁）先于任何消息写入，
 *   并发请求只有一个能赢得状态迁移，失败方零写入（状态可安全重试）。
 * - 出题一致性门禁（审计 F-06）：题目正文必须真的考察后端指定的目标技能。
 *   强制改写 skill 标签不算一致——标签只决定"记在哪个技能名下"，正文才决定"考了什么"。
 *   每轮出题最多生成 {@value #MAX_QUESTION_ATTEMPTS} 次：规则优先判定，规则无法判定时才调用 AI 兜底；
 *   两次都不一致则整轮失败、零写入（不落库题目，也不产生任何覆盖）。
 */
@Slf4j
@Service
public class InterviewSessionServiceImpl implements InterviewSessionService {

    /**
     * 单轮出题的最大生成次数：首次不一致 / 重复允许重试一次，两次都不通过必须换候选技能。
     */
    private static final int MAX_QUESTION_ATTEMPTS = 2;

    /**
     * 单轮出题最多尝试的候选技能数（主目标 + 兜底），保证重试次数有限、不会无限循环。
     */
    private static final int MAX_CANDIDATE_SKILLS = 3;

    private static final String MESSAGE_TYPE_QUESTION = "QUESTION";
    private static final String MESSAGE_TYPE_ANSWER = "ANSWER";
    private static final String MESSAGE_TYPE_ANALYSIS = "ANALYSIS";
    private static final String ROLE_AI = "AI";
    private static final String ROLE_USER = "USER";

    private final InterviewSessionMapper interviewSessionMapper;

    private final InterviewMessageMapper interviewMessageMapper;

    private final JobDescriptionMapper jobDescriptionMapper;

    private final JobDescriptionVersionMapper jobDescriptionVersionMapper;

    private final JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    private final ResumeMapper resumeMapper;

    private final ResumeAnalysisMapper resumeAnalysisMapper;

    private final InterviewAiService interviewAiService;

    private final AiCallRecorder aiCallRecorder;

    private final InterviewDecisionMaker decisionMaker;

    private final InterviewContextAssembler contextAssembler;

    private final InterviewStateMachine stateMachine;

    private final CoverageAnalyzer coverageAnalyzer;

    private final FollowUpGovernor followUpGovernor;

    private final SkillNameNormalizer skillNameNormalizer;

    private final CurrentUserProvider currentUserProvider;

    private final JsonMapper jsonMapper;

    private final TransactionTemplate transactionTemplate;

    public InterviewSessionServiceImpl(InterviewSessionMapper interviewSessionMapper,
                                       InterviewMessageMapper interviewMessageMapper,
                                       JobDescriptionMapper jobDescriptionMapper,
                                       JobDescriptionVersionMapper jobDescriptionVersionMapper,
                                       JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper,
                                       ResumeMapper resumeMapper,
                                       ResumeAnalysisMapper resumeAnalysisMapper,
                                       InterviewAiService interviewAiService,
                                       AiCallRecorder aiCallRecorder,
                                       InterviewDecisionMaker decisionMaker,
                                       InterviewContextAssembler contextAssembler,
                                       InterviewStateMachine stateMachine,
                                       CoverageAnalyzer coverageAnalyzer,
                                       FollowUpGovernor followUpGovernor,
                                       SkillNameNormalizer skillNameNormalizer,
                                       CurrentUserProvider currentUserProvider,
                                       JsonMapper jsonMapper,
                                       TransactionTemplate transactionTemplate) {
        this.interviewSessionMapper = interviewSessionMapper;
        this.interviewMessageMapper = interviewMessageMapper;
        this.jobDescriptionMapper = jobDescriptionMapper;
        this.jobDescriptionVersionMapper = jobDescriptionVersionMapper;
        this.jobDescriptionAnalysisMapper = jobDescriptionAnalysisMapper;
        this.resumeMapper = resumeMapper;
        this.resumeAnalysisMapper = resumeAnalysisMapper;
        this.interviewAiService = interviewAiService;
        this.aiCallRecorder = aiCallRecorder;
        this.decisionMaker = decisionMaker;
        this.contextAssembler = contextAssembler;
        this.stateMachine = stateMachine;
        this.coverageAnalyzer = coverageAnalyzer;
        this.followUpGovernor = followUpGovernor;
        this.skillNameNormalizer = skillNameNormalizer;
        this.currentUserProvider = currentUserProvider;
        this.jsonMapper = jsonMapper;
        this.transactionTemplate = transactionTemplate;
    }

    // ==================== 创建会话 ====================

    @Override
    public InterviewSessionVO createSession(CreateInterviewSessionDTO dto) {
        Long currentUserId = currentUserProvider.getCurrentUserId();
        // 业务规则：绑定对象必须真实存在且属于当前用户，阻止无效/跨用户会话写入
        JobDescriptionVersion version = jobDescriptionVersionMapper.selectById(dto.getJdVersionId());
        if (version == null) {
            throw new IllegalArgumentException("JD版本不存在");
        }
        JobDescription jd = jobDescriptionMapper.selectOne(
                new LambdaQueryWrapper<JobDescription>()
                        .eq(JobDescription::getId, version.getJobDescriptionId())
                        .eq(JobDescription::getUserId, currentUserId)
                        .eq(JobDescription::getDeleted, 0));
        if (jd == null) {
            // 他人 JD 一律视为不存在，不暴露资源存在性
            throw new IllegalArgumentException("JD版本不存在");
        }
        Resume resume = resumeMapper.selectOne(
                new LambdaQueryWrapper<Resume>()
                        .eq(Resume::getId, dto.getResumeId())
                        .eq(Resume::getUserId, currentUserId)
                        .eq(Resume::getDeleted, 0));
        if (resume == null) {
            throw new IllegalArgumentException("简历不存在");
        }

        LocalDateTime now = LocalDateTime.now();
        InterviewSession session = new InterviewSession();
        // 归属用户由认证上下文决定，客户端无法指定
        session.setUserId(currentUserId);
        session.setJobDescriptionVersionId(dto.getJdVersionId());
        session.setResumeId(dto.getResumeId());
        session.setStatus(InterviewStatus.INIT.name());
        // 新建会话必然是未生成报告状态，显式设置 0，与数据库默认值保持一致
        session.setReportStatus(0);
        session.setCreateTime(now);
        session.setUpdateTime(now);
        interviewSessionMapper.insert(session);
        return buildSessionVO(session);
    }

    // ==================== 开始面试（首题） ====================

    @Override
    public InterviewMessageVO start(Long sessionId) {
        InterviewSession session = getSessionOrThrow(sessionId);
        InterviewStatus status = stateMachine.parse(session.getStatus());
        stateMachine.assertStatus(status, InterviewStatus.INIT, "开始面试");

        // 面试前置条件：JD 与简历必须先完成 AI 解析，结构化分析是面试的唯一依据
        JdAnalysisResult jdAnalysis = loadJdAnalysis(session.getJobDescriptionVersionId());
        ResumeAnalysisResult resumeAnalysis = loadResumeAnalysis(session.getResumeId());
        List<String> jdSkillsByImportance = contextAssembler.jdSkillsByImportance(jdAnalysis);
        if (jdSkillsByImportance.isEmpty()) {
            throw new IllegalArgumentException("JD分析结果中没有技能信息，无法开始面试");
        }
        List<JdSkillView> jdSkills = contextAssembler.jdSkillViews(jdAnalysis);
        String initialSkill = contextAssembler.selectInitialSkill(jdAnalysis, resumeAnalysis);

        // AI 出题（事务外）+ 一致性门禁 + 重复门禁：两次不通过则换候选技能，全部失败则零写入
        QuestionGenerationResult question = generateConsistentQuestion(
                session, sessionId,
                List.of(new QuestionRequest(initialSkill, null, null, null, false)),
                QuestionHistory.empty(), jdAnalysis, resumeAnalysis, List.of(), jdSkills);
        // 持久化事实来源（R2 / R4）：会话首题固定为 INITIAL，必须在落库前写入
        question.setProducedBy(QuestionHistory.PRODUCED_BY_INITIAL);

        // 单事务写入：状态 CAS 抢占（INIT → WAIT_ANSWER）先于消息写入，失败方零写入
        return transactionTemplate.execute(statusTx -> {
            stateMachine.assertTransitionAllowed(InterviewStatus.INIT, InterviewStatus.QUESTION);
            stateMachine.assertTransitionAllowed(InterviewStatus.QUESTION, InterviewStatus.WAIT_ANSWER);
            LocalDateTime now = LocalDateTime.now();
            int updated = interviewSessionMapper.updateStatusIfCurrent(
                    sessionId, InterviewStatus.INIT.name(), InterviewStatus.WAIT_ANSWER.name(),
                    question.getCurrentSkill(), now, null);
            if (updated == 0) {
                throw new IllegalArgumentException("面试状态已变化，请刷新后重试");
            }
            InterviewMessage message = buildQuestionMessage(sessionId, question);
            interviewMessageMapper.insert(message);
            return toMessageVO(message);
        });
    }

    // ==================== 提交回答 ====================

    @Override
    public SubmitAnswerResultVO submitAnswer(Long sessionId, String content) {
        InterviewSession session = getSessionOrThrow(sessionId);
        InterviewStatus status = stateMachine.parse(session.getStatus());
        stateMachine.assertStatus(status, InterviewStatus.WAIT_ANSWER, "提交回答");

        InterviewMessage questionMessage = findLatestMessage(sessionId, MESSAGE_TYPE_QUESTION);
        if (questionMessage == null) {
            throw new IllegalArgumentException("面试尚未开始，无法提交回答");
        }

        JdAnalysisResult jdAnalysis = loadJdAnalysis(session.getJobDescriptionVersionId());
        ResumeAnalysisResult resumeAnalysis = loadResumeAnalysis(session.getResumeId());
        List<JdSkillView> jdSkills = contextAssembler.jdSkillViews(jdAnalysis);
        List<InterviewMessage> existingMessages = listMessages(sessionId);

        // 回答次数上限前置校验：必须在任何 AI 调用之前拒绝第 21 次提交，
        // 保证该请求零 AI 调用、零 ANSWER/ANALYSIS 写入（上限是"有效回答"次数，不是请求次数）
        CoverageResult beforeSubmit = coverageAnalyzer.analyze(existingMessages, jdSkills);
        if (beforeSubmit.persistedAnswerCount() >= InterviewDecisionMaker.MAX_ANSWERED_ROUNDS) {
            throw new IllegalArgumentException(
                    "本场面试已达到最大回答次数（" + InterviewDecisionMaker.MAX_ANSWERED_ROUNDS + " 次），无法继续提交回答");
        }

        // AI 分析（事务外）：失败时零写入，会话停留在 WAIT_ANSWER 可安全重试。
        // 唯一日志记录点：成功在全部校验通过后记录；失败按 attempted 语义记录并原样传播
        //
        // 分析上下文边界（审计 F-09）：只传当前题目、当前回答、当前技能的 JD 要求与简历证据，
        // 不传全局岗位要求、不传其他技能要求。questionType / reason 用于说明"这题本来想考什么"。
        QuestionGenerationResult questionMeta = parseQuestionMeta(questionMessage);
        var analysisInput = contextAssembler.buildAnalysisInput(
                jdAnalysis, resumeAnalysis,
                questionMessage.getSkill(), questionMessage.getLevel(),
                questionMessage.getContent(), content,
                questionMeta == null ? null : questionMeta.getQuestionType(),
                questionMeta == null ? null : questionMeta.getReason());
        LocalDateTime aiStartTime = LocalDateTime.now();
        AiResult<AnswerAnalysisResult> analysisOutcome;
        try {
            analysisOutcome = interviewAiService.analyzeAnswer(analysisInput);
        } catch (AiServiceException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_ANSWER_ANALYSIS, session.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId, e, null, aiStartTime);
            throw e;
        } catch (RuntimeException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_ANSWER_ANALYSIS, session.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId,
                    AiErrorType.UNEXPECTED, e, null, aiStartTime);
            throw e;
        }
        aiCallRecorder.recordSuccess(AiCallRecorder.SCENE_ANSWER_ANALYSIS, session.getUserId(),
                AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId, analysisOutcome.call(), aiStartTime);
        AnswerAnalysisResult analysis = analysisOutcome.content();

        // 后端约束：分析对象必须是当前考察技能。
        // 不接受"改写标签"式的一致性——分析的是别的技能就整轮作废（零写入，可重试），
        // 否则覆盖统计会把没考察过的技能算成已考察（审计 F-02）。
        if (!skillNameNormalizer.sameSkill(analysis.getCurrentSkill(), questionMessage.getSkill())) {
            throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                    "AI分析结果与当前考察技能不一致（分析：" + analysis.getCurrentSkill()
                            + "，题目：" + questionMessage.getSkill() + "），请重试");
        }
        // 同一技能身份的展示变体（大小写/空白/别名）统一为题目侧名称，避免同一技能在报告里分裂
        analysis.setCurrentSkill(questionMessage.getSkill());

        // 当前回答必须参与本轮结束判断：把待写入的 ANSWER / ANALYSIS 一并纳入覆盖分析，
        // 先校验三元组有效性再计入覆盖，不提前把候选技能写进覆盖集合
        List<InterviewMessage> withPendingAnswer = new ArrayList<>(existingMessages);
        withPendingAnswer.add(buildAnswerMessage(sessionId, content));
        withPendingAnswer.add(buildAnalysisMessage(sessionId, analysis));
        CoverageResult afterSubmit = coverageAnalyzer.analyze(withPendingAnswer, jdSkills);

        // 追问治理（审计 F-01）：连续追问、累计追问、追问方向重复任一触发时不允许继续追问。
        // 计数口径完全来自已持久化的问题序列（existingMessages），不依赖任何内存计数器，
        // 因此 AI 失败 / 回滚 / 重复提交都不会虚增次数。
        QuestionHistory history = followUpGovernor.historyOf(existingMessages);
        FollowUpAssessment assessment = followUpGovernor.assess(
                questionMessage.getSkill(), analysis.getFollowUpDirection(), history,
                jdSkills, afterSubmit.coveredSkills());

        EndRuleContext endContext = EndRuleContext.from(
                afterSubmit, status, questionMessage.getSkill(), analysis.getSuggestedNextAction());
        InterviewDecision decision = decisionMaker.decide(analysis, jdSkills, endContext, assessment);

        // 单事务写入：状态 CAS 抢占（WAIT_ANSWER → 决策状态）先于消息写入，失败方零写入
        return transactionTemplate.execute(statusTx -> {
            stateMachine.assertTransitionAllowed(InterviewStatus.WAIT_ANSWER, InterviewStatus.ANALYZE);
            stateMachine.assertTransitionAllowed(InterviewStatus.ANALYZE, decision.nextStatus());

            LocalDateTime now = LocalDateTime.now();
            boolean switching = decision.nextStatus() == InterviewStatus.SWITCH;
            int updated = interviewSessionMapper.updateStatusIfCurrent(
                    sessionId, InterviewStatus.WAIT_ANSWER.name(), decision.nextStatus().name(),
                    switching ? decision.nextSkill() : null,
                    now, decision.nextStatus().isTerminal() ? now : null);
            if (updated == 0) {
                throw new IllegalArgumentException("面试状态已变化，请刷新后重试");
            }
            // 上限复核（持有会话行锁）：并发提交时可能同时通过事务外预检查，
            // 必须在行锁内再次确认，避免写入第 21 条回答（超限即整体回滚，状态一并回退）
            int persistedAnswers = countAnswered(sessionId);
            if (persistedAnswers >= InterviewDecisionMaker.MAX_ANSWERED_ROUNDS) {
                throw new IllegalArgumentException(
                        "本场面试已达到最大回答次数（" + InterviewDecisionMaker.MAX_ANSWERED_ROUNDS + " 次），无法继续提交回答");
            }
            // 状态值存在 ABA 场景：并发"提交 → 下一题"链路会把状态带回 WAIT_ANSWER，
            // CAS 成功但等待回答的问题已不是本请求分析的那一题。
            // 此时已持有会话行锁（CAS 获得），复核最新问题仍是本请求的问题消息，防止回答与分析错配。
            InterviewMessage latestQuestion = findLatestMessage(sessionId, MESSAGE_TYPE_QUESTION);
            if (latestQuestion == null || !latestQuestion.getId().equals(questionMessage.getId())) {
                throw new IllegalArgumentException("面试状态已变化，请刷新后重试");
            }

            InterviewMessage answerMessage = buildAnswerMessage(sessionId, content);
            interviewMessageMapper.insert(answerMessage);
            InterviewMessage analysisMessage = buildAnalysisMessage(sessionId, analysis);
            interviewMessageMapper.insert(analysisMessage);

            SubmitAnswerResultVO vo = new SubmitAnswerResultVO();
            vo.setSessionId(sessionId);
            vo.setStatus(decision.nextStatus().name());
            vo.setAnalysis(analysis);
            return vo;
        });
    }

    // ==================== 生成下一题 ====================

    @Override
    public InterviewMessageVO nextQuestion(Long sessionId) {
        InterviewSession session = getSessionOrThrow(sessionId);
        InterviewStatus status = stateMachine.parse(session.getStatus());
        if (status != InterviewStatus.FOLLOW_UP && status != InterviewStatus.SWITCH) {
            throw new IllegalArgumentException(
                    "当前状态不允许生成下一题（当前状态：" + status + "）");
        }

        InterviewMessage lastAnalysisMessage = findLatestMessage(sessionId, MESSAGE_TYPE_ANALYSIS);
        AnswerAnalysisResult lastAnalysis = parseAnalysis(lastAnalysisMessage);
        String targetSkill = session.getCurrentSkill();
        if (targetSkill == null || targetSkill.isBlank()) {
            targetSkill = lastAnalysis.getCurrentSkill();
        }

        JdAnalysisResult jdAnalysis = loadJdAnalysis(session.getJobDescriptionVersionId());
        ResumeAnalysisResult resumeAnalysis = loadResumeAnalysis(session.getResumeId());
        List<JdSkillView> jdSkills = contextAssembler.jdSkillViews(jdAnalysis);
        List<InterviewMessage> messages = listMessages(sessionId);
        // 已考察技能以覆盖分析为准（有效三元组），不用"消息里出现过的技能"代替
        List<String> analyzedSkills = coverageAnalyzer.analyze(messages, jdSkills).coveredSkills();
        // 问题历史：连续/累计追问次数与已用过的追问方向，全部来自已持久化的问题记录
        QuestionHistory history = followUpGovernor.historyOf(messages);

        // 候选技能：主目标（仍有追问额度时）+ 治理兜底技能。
        // 主目标连续两次生成的题目都与历史重复时依次尝试下一个候选，保证重试次数有限、不无限循环；
        // 一致性失败不在此列——那属于模型产不出合规题目，必须明确失败而不是悄悄换话题。
        List<String> candidateSkills = followUpGovernor.candidateSkills(
                targetSkill, history, jdSkills, analyzedSkills, MAX_CANDIDATE_SKILLS);
        if (candidateSkills.isEmpty()) {
            throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                    "当前没有可用的考察技能（追问额度已用尽且无其他合法技能），无法生成下一题");
        }
        QuestionGenerationResult question = generateConsistentQuestion(
                session, sessionId,
                buildQuestionRequests(candidateSkills, targetSkill, lastAnalysis, history,
                        status == InterviewStatus.FOLLOW_UP),
                history, jdAnalysis, resumeAnalysis, analyzedSkills, jdSkills);
        // 持久化事实来源（R2 / R4）：按"后端最终动作 + 最终题目技能"判定，必须在落库前写入
        question.setProducedBy(resolveProducedBy(status, targetSkill, question.getCurrentSkill()));

        // 单事务写入：状态 CAS 抢占（FOLLOW_UP/SWITCH → WAIT_ANSWER）先于消息写入，失败方零写入
        return transactionTemplate.execute(statusTx -> {
            stateMachine.assertTransitionAllowed(status, InterviewStatus.QUESTION);
            stateMachine.assertTransitionAllowed(InterviewStatus.QUESTION, InterviewStatus.WAIT_ANSWER);
            LocalDateTime now = LocalDateTime.now();
            int updated = interviewSessionMapper.updateStatusIfCurrent(
                    sessionId, status.name(), InterviewStatus.WAIT_ANSWER.name(),
                    question.getCurrentSkill(), now, null);
            if (updated == 0) {
                throw new IllegalArgumentException("面试状态已变化，请刷新后重试");
            }
            InterviewMessage message = buildQuestionMessage(sessionId, question);
            interviewMessageMapper.insert(message);
            return toMessageVO(message);
        });
    }

    // ==================== 手动结束 ====================

    @Override
    public InterviewSessionVO end(Long sessionId) {
        InterviewSession session = getSessionOrThrow(sessionId);
        InterviewStatus status = stateMachine.parse(session.getStatus());
        if (status.isTerminal()) {
            throw new IllegalArgumentException("面试已结束，不能重复结束");
        }
        // 结束 CAS：任何非终态 → END 的单条原子迁移（END 是吸收态）。
        // 与在途提交/出题的 CAS 通过行锁互斥；END 一旦提交，在途请求的 CAS 全部失败，杜绝复活。
        LocalDateTime now = LocalDateTime.now();
        int updated = interviewSessionMapper.endIfNotEnded(sessionId, now);
        if (updated == 0) {
            throw new IllegalArgumentException("面试已结束，不能重复结束");
        }
        session.setStatus(InterviewStatus.END.name());
        session.setEndTime(now);
        session.setUpdateTime(now);
        return buildSessionVO(session);
    }

    // ==================== 查询 ====================

    @Override
    public InterviewSessionVO getSession(Long sessionId) {
        InterviewSession session = getSessionOrThrow(sessionId);
        InterviewSessionVO vo = buildSessionVO(session);
        vo.setAnsweredCount(countAnswered(sessionId));
        vo.setAnalyzedSkills(listAnalyzedSkills(sessionId));
        return vo;
    }

    @Override
    public List<InterviewSessionVO> listSessions() {
        Long userId = currentUserProvider.getCurrentUserId();
        List<InterviewSession> sessions = interviewSessionMapper.selectList(
                new LambdaQueryWrapper<InterviewSession>()
                        .eq(InterviewSession::getUserId, userId)
                        .orderByDesc(InterviewSession::getId));
        if (sessions.isEmpty()) {
            return List.of();
        }

        // 批量取 JD 版本标题，避免逐条查询（MVP 规模下按会话补轮数）
        List<Long> jdVersionIds = sessions.stream()
                .map(InterviewSession::getJobDescriptionVersionId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        Map<Long, String> jdTitleMap = new HashMap<>();
        if (!jdVersionIds.isEmpty()) {
            jobDescriptionVersionMapper.selectBatchIds(jdVersionIds)
                    .forEach(version -> jdTitleMap.put(version.getId(), version.getTitle()));
        }

        List<InterviewSessionVO> result = new ArrayList<>();
        for (InterviewSession session : sessions) {
            InterviewSessionVO vo = buildSessionVO(session);
            vo.setJdTitle(jdTitleMap.get(session.getJobDescriptionVersionId()));
            vo.setAnsweredCount(countAnswered(session.getId()));
            result.add(vo);
        }
        return result;
    }

    @Override
    public List<InterviewMessageVO> getMessages(Long sessionId) {
        getSessionOrThrow(sessionId);
        return interviewMessageMapper.selectList(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, sessionId)
                                .orderByAsc(InterviewMessage::getId))
                .stream()
                .map(this::toMessageVO)
                .toList();
    }

    // ==================== 私有辅助 ====================

    /**
     * 出题门禁：生成 → 强制 skill 标签 → 正文一致性判定 → 重复判定。
     *
     * <p>判定顺序固定为"规则优先、AI 兜底"，三态语义<b>只有 CONSISTENT 放行</b>：
     * <ol>
     *   <li>正文命中目标技能 → CONSISTENT，采用；</li>
     *   <li>正文命中 JD 中<b>其他</b>技能 → INCONSISTENT，重试（不消耗判定调用）；</li>
     *   <li>正文没有任何技能名 → 规则无法判定，调用 AI 判定：
     *       AI 判 CONSISTENT 则采用，AI 判 INCONSISTENT 则重试，
     *       AI 仍判 {@code UNDETERMINED} → <b>失败关闭</b>（不放行未经确认的题目）。</li>
     * </ol>
     *
     * <p>通过一致性后还要过<b>重复门禁</b>（审计 F-01 / 业务规则 R3）：
     * 与历史问题确定性重复或高相似度重复的题目不得落库，否则面试会在同一考察点上反复出题，
     * 并且每一道重复题都会各自构成有效三元组、虚增覆盖与有效回答数。
     *
     * <p>两类失败的处置<b>刻意不同</b>：
     * <ul>
     *   <li><b>一致性失败</b>：同一目标技能 {@value #MAX_QUESTION_ATTEMPTS} 次生成都不一致 → 立即失败，
     *       不切换到别的技能。第一组 F-06 契约要求"两次都不一致必须明确失败"，
     *       换技能会让"题目与目标技能不符"这个事实被掩盖成"面试换了个话题"；</li>
     *   <li><b>重复失败</b>：该技能确实已经没有新问题可问，按候选序列切换技能（R5），
     *       全部候选都重复才失败。</li>
     * </ul>
     *
     * <p>两种失败都<b>尚未进入写事务</b>，QUESTION / ANSWER / ANALYSIS 与覆盖、状态全部零写入。
     *
     * @param requests 候选出题请求（第一个为主目标技能，其后为治理兜底技能）
     */
    private QuestionGenerationResult generateConsistentQuestion(InterviewSession session,
                                                                Long sessionId,
                                                                List<QuestionRequest> requests,
                                                                QuestionHistory history,
                                                                JdAnalysisResult jdAnalysis,
                                                                ResumeAnalysisResult resumeAnalysis,
                                                                List<String> analyzedSkills,
                                                                List<JdSkillView> jdSkills) {
        // 失败语义分两类，绝不能混为一谈：
        //   · 一致性失败是"模型对目标技能产不出合规题目"，换技能也治不好，
        //     第一组 F-06 契约要求"每轮最多生成 2 次，两次都不一致必须明确失败"——直接失败，不换技能；
        //   · 重复失败是"这个技能已经没有新问题可问了"，换技能确实能继续——按候选序列切换。
        for (QuestionRequest request : requests) {
            boolean rejectedByConsistency = false;
            for (int attempt = 1; attempt <= MAX_QUESTION_ATTEMPTS; attempt++) {
                QuestionPromptInput input = contextAssembler.buildQuestionInput(
                        jdAnalysis, resumeAnalysis, request.skill(), request.level(), analyzedSkills,
                        request.direction(), request.summary(), history, request.followUp());
                QuestionGenerationResult question = requestQuestion(session, sessionId, input);
                // 标签由后端强制为目标技能：AI 返回的标签不参与正文一致性判断，也不允许越界落库
                question.setCurrentSkill(request.skill());

                QuestionConsistency verdict = QuestionTextSkillMatcher.ruleCheck(
                        question.getQuestion(), request.skill(), jdSkills, skillNameNormalizer);
                if (verdict == QuestionConsistency.UNDETERMINED) {
                    verdict = judgeQuestionConsistency(session, sessionId, request.skill(), question.getQuestion());
                    if (verdict == QuestionConsistency.UNDETERMINED) {
                        log.warn("出题一致性无法确认，按失败关闭处理：sessionId={}, targetSkill={}, question={}",
                                sessionId, request.skill(), question.getQuestion());
                        throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                                "AI无法确认题目与目标技能「" + request.skill() + "」的一致性，已拒绝该题目，请重试");
                    }
                }
                if (verdict != QuestionConsistency.CONSISTENT) {
                    log.warn("出题正文与目标技能不一致，第 {}/{} 次生成被拒绝：sessionId={}, targetSkill={}, "
                                    + "question={}, 正文命中技能={}",
                            attempt, MAX_QUESTION_ATTEMPTS, sessionId, request.skill(), question.getQuestion(),
                            QuestionTextSkillMatcher.firstMatchedSkill(
                                    question.getQuestion(), jdSkills, skillNameNormalizer));
                    rejectedByConsistency = true;
                    continue;
                }
                DuplicateVerdict duplicate = followUpGovernor.checkQuestionText(
                        question.getQuestion(), request.skill(), history);
                if (duplicate.duplicate()) {
                    log.warn("生成的问题与历史重复（{}），第 {}/{} 次生成被拒绝：sessionId={}, targetSkill={}, "
                                    + "question={}, 命中历史问题={}",
                            duplicate.kind(), attempt, MAX_QUESTION_ATTEMPTS, sessionId, request.skill(),
                            question.getQuestion(), duplicate.matchedQuestion());
                    continue;
                }
                return question;
            }
            if (rejectedByConsistency) {
                throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                        "AI生成的题目与目标技能「" + request.skill() + "」不一致（已尝试 "
                                + MAX_QUESTION_ATTEMPTS + " 次生成），已拒绝该题目，请重试");
            }
            log.warn("技能 {} 在 {} 次生成内题目均与历史重复，尝试下一个候选技能：sessionId={}",
                    request.skill(), MAX_QUESTION_ATTEMPTS, sessionId);
        }
        throw new AiServiceException(AiErrorType.BUSINESS_VALIDATION,
                "AI生成的题目与历史问题重复（已尝试 " + requests.size() + " 个候选技能），已拒绝该题目，请重试");
    }

    /**
     * 构建候选出题请求：主目标技能沿用本轮分析的层级 / 追问方向 / 回答摘要；
     * 兜底技能按"切换后的首个问题"处理（不携带上一题的追问方向，避免把旧技能的方向带到新技能）。
     *
     * <p>方向传递有三重门禁（审计 R4 / 跨技能污染）：
     * <ol>
     *   <li>本轮后端动作必须是 FOLLOW_UP（SWITCH 一律不带方向）；</li>
     *   <li>目标技能身份必须与上一条 ANALYSIS 的技能身份一致（不把别的技能的方向带过来）；</li>
     *   <li>方向本身非空。</li>
     * </ol>
     * 只判断"上一条 ANALYSIS 是否存在"是不够的——切换场景下那条 ANALYSIS 属于上一个技能。
     */
    private List<QuestionRequest> buildQuestionRequests(List<String> candidateSkills,
                                                        String primarySkill,
                                                        AnswerAnalysisResult lastAnalysis,
                                                        QuestionHistory history,
                                                        boolean followUpAction) {
        List<QuestionRequest> requests = new ArrayList<>();
        for (String skill : candidateSkills) {
            boolean primary = skillNameNormalizer.sameSkill(skill, primarySkill);
            // 该技能此前已问过问题 → 本次是追问；否则是初始问题 / 切换后的首个问题
            boolean followUp = history.questionCount(skillNameNormalizer.identityOf(skill)) > 0;
            String direction = resolveFollowUpDirection(primary, followUpAction, skill, lastAnalysis);
            if (primary && followUp && direction != null) {
                requests.add(new QuestionRequest(skill, lastAnalysis.getCapabilityLevel(),
                        direction, lastAnalysis.getAnswerSummary(), true));
            } else {
                requests.add(new QuestionRequest(skill, null, null, null, followUp));
            }
        }
        return requests;
    }

    /**
     * 追问方向的传递条件：动作是 FOLLOW_UP、技能身份与方向来源一致、方向非空。
     *
     * @return 可传给模型的追问方向；任一条件不满足返回 null（宁可不给，也不能给错技能的方向）
     */
    private String resolveFollowUpDirection(boolean primary,
                                            boolean followUpAction,
                                            String skill,
                                            AnswerAnalysisResult lastAnalysis) {
        if (!primary || !followUpAction || lastAnalysis == null) {
            return null;
        }
        String direction = lastAnalysis.getFollowUpDirection();
        if (direction == null || direction.isBlank()) {
            return null;
        }
        if (!skillNameNormalizer.sameSkill(lastAnalysis.getCurrentSkill(), skill)) {
            return null;
        }
        return direction;
    }

    /**
     * 判定一道题的后端动作（持久化事实来源，审计 R2 / R4）。
     *
     * <p>规则：
     * <ul>
     *   <li>会话首题 → INITIAL（由 {@code start} 直接设置，不走本方法）；</li>
     *   <li>状态为 SWITCH → SWITCH；</li>
     *   <li>状态为 FOLLOW_UP 且最终题目技能身份 == 决策目标技能身份 → FOLLOW_UP；</li>
     *   <li>状态为 FOLLOW_UP 但最终题目技能不同（候选回退）→ SWITCH；</li>
     *   <li>任一技能身份无法确定 → 失败关闭为 SWITCH（<b>不得</b>误标成 FOLLOW_UP 消耗额度）。</li>
     * </ul>
     */
    private String resolveProducedBy(InterviewStatus status, String targetSkill, String finalSkill) {
        if (status != InterviewStatus.FOLLOW_UP) {
            return QuestionHistory.PRODUCED_BY_SWITCH;
        }
        String targetIdentity = skillNameNormalizer.identityOf(targetSkill);
        String finalIdentity = skillNameNormalizer.identityOf(finalSkill);
        if (targetIdentity == null || finalIdentity == null) {
            return QuestionHistory.PRODUCED_BY_SWITCH;
        }
        return targetIdentity.equals(finalIdentity)
                ? QuestionHistory.PRODUCED_BY_FOLLOW_UP
                : QuestionHistory.PRODUCED_BY_SWITCH;
    }

    /**
     * 一次出题请求：目标技能 + 层级 / 追问方向 / 上一轮摘要 + 是否为追问。
     */
    private record QuestionRequest(String skill, String level, String direction, String summary,
                                   boolean followUp) {
    }

    /**
     * 单次出题调用（事务外）。唯一日志记录点：成功在全部校验通过后记录；失败按 attempted 语义记录并原样传播。
     */
    private QuestionGenerationResult requestQuestion(InterviewSession session, Long sessionId,
                                                     QuestionPromptInput input) {
        LocalDateTime aiStartTime = LocalDateTime.now();
        AiResult<QuestionGenerationResult> outcome;
        try {
            outcome = interviewAiService.generateQuestion(input);
        } catch (AiServiceException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_QUESTION_GENERATION, session.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId, e, null, aiStartTime);
            throw e;
        } catch (RuntimeException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_QUESTION_GENERATION, session.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId,
                    AiErrorType.UNEXPECTED, e, null, aiStartTime);
            throw e;
        }
        aiCallRecorder.recordSuccess(AiCallRecorder.SCENE_QUESTION_GENERATION, session.getUserId(),
                AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId, outcome.call(), aiStartTime);
        return outcome.content();
    }

    /**
     * 一致性判定的 AI 兜底调用（事务外）。判定本身失败按 UNEXPECTED / 结构化异常记录并原样传播：
     * 无法判定时不放行未经校验的题目。
     */
    private QuestionConsistency judgeQuestionConsistency(InterviewSession session, Long sessionId,
                                                         String targetSkill, String questionText) {
        LocalDateTime aiStartTime = LocalDateTime.now();
        AiResult<QuestionConsistencyResult> outcome;
        try {
            outcome = interviewAiService.checkQuestionConsistency(targetSkill, questionText);
        } catch (AiServiceException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_QUESTION_CONSISTENCY, session.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId, e, null, aiStartTime);
            throw e;
        } catch (RuntimeException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_QUESTION_CONSISTENCY, session.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId,
                    AiErrorType.UNEXPECTED, e, null, aiStartTime);
            throw e;
        }
        aiCallRecorder.recordSuccess(AiCallRecorder.SCENE_QUESTION_CONSISTENCY, session.getUserId(),
                AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId, outcome.call(), aiStartTime);
        // verdict 已由 AI 服务的 @Pattern 限定为三态之一，此处不会出现未知值
        return QuestionConsistency.valueOf(outcome.content().getVerdict());
    }

    private InterviewSession getSessionOrThrow(Long sessionId) {
        // 归属校验：id + 当前用户，他人会话一律视为不存在（start/answers/next-question/end/详情/消息共用）
        InterviewSession session = interviewSessionMapper.selectOne(
                new LambdaQueryWrapper<InterviewSession>()
                        .eq(InterviewSession::getId, sessionId)
                        .eq(InterviewSession::getUserId, currentUserProvider.getCurrentUserId()));
        if (session == null) {
            throw new IllegalArgumentException("面试会话不存在");
        }
        return session;
    }

    private JdAnalysisResult loadJdAnalysis(Long jdVersionId) {
        JobDescriptionVersion version = jobDescriptionVersionMapper.selectById(jdVersionId);
        if (version == null) {
            throw new IllegalArgumentException("JD版本不存在");
        }
        JobDescriptionAnalysis analysis = jobDescriptionAnalysisMapper.selectOne(
                new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, jdVersionId)
                        .orderByDesc(JobDescriptionAnalysis::getId)
                        .last("LIMIT 1"));
        if (analysis == null || analysis.getAnalysisResult() == null) {
            throw new IllegalArgumentException("该JD尚未完成AI解析，请先解析JD再开始面试");
        }
        try {
            return jsonMapper.readValue(analysis.getAnalysisResult(), JdAnalysisResult.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("JD分析结果数据异常", e);
        }
    }

    private ResumeAnalysisResult loadResumeAnalysis(Long resumeId) {
        ResumeAnalysis analysis = resumeAnalysisMapper.selectOne(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getResumeId, resumeId)
                        .orderByDesc(ResumeAnalysis::getId)
                        .last("LIMIT 1"));
        if (analysis == null || analysis.getAnalysisResult() == null) {
            throw new IllegalArgumentException("该简历尚未完成AI解析，请先解析简历再开始面试");
        }
        try {
            return jsonMapper.readValue(analysis.getAnalysisResult(), ResumeAnalysisResult.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("简历分析结果数据异常", e);
        }
    }

    private InterviewMessage findLatestMessage(Long sessionId, String messageType) {
        return interviewMessageMapper.selectOne(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, sessionId)
                        .eq(InterviewMessage::getMessageType, messageType)
                        .orderByDesc(InterviewMessage::getId)
                        .last("LIMIT 1"));
    }

    private List<InterviewMessage> listMessages(Long sessionId) {
        return interviewMessageMapper.selectList(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, sessionId)
                        .orderByAsc(InterviewMessage::getId));
    }

    /**
     * 会话已考察技能（展示用）：ANALYSIS 消息上出现过的技能名去重。
     *
     * 注意：这是<b>展示</b>字段，不是技能覆盖口径——覆盖统计必须使用
     * {@link CoverageAnalyzer}（有效三元组 + 只统计 high 技能），两者不可混用。
     */
    private List<String> listAnalyzedSkills(Long sessionId) {
        return interviewMessageMapper.selectList(
                        new LambdaQueryWrapper<InterviewMessage>()
                                .eq(InterviewMessage::getSessionId, sessionId)
                                .eq(InterviewMessage::getMessageType, MESSAGE_TYPE_ANALYSIS)
                                .orderByAsc(InterviewMessage::getId))
                .stream()
                .map(InterviewMessage::getSkill)
                .filter(skill -> skill != null && !skill.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new))
                .stream()
                .toList();
    }

    private int countAnswered(Long sessionId) {
        return Math.toIntExact(interviewMessageMapper.selectCount(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, sessionId)
                        .eq(InterviewMessage::getMessageType, MESSAGE_TYPE_ANSWER)));
    }

    private InterviewMessage buildQuestionMessage(Long sessionId, QuestionGenerationResult question) {
        InterviewMessage message = new InterviewMessage();
        message.setSessionId(sessionId);
        message.setRole(ROLE_AI);
        message.setMessageType(MESSAGE_TYPE_QUESTION);
        message.setSkill(question.getCurrentSkill());
        message.setLevel(question.getCapabilityLevel());
        message.setContent(question.getQuestion());
        message.setStructuredData(toJson(question, "问题结构化数据"));
        message.setCreateTime(LocalDateTime.now());
        return message;
    }

    private InterviewMessage buildAnswerMessage(Long sessionId, String content) {
        InterviewMessage message = new InterviewMessage();
        message.setSessionId(sessionId);
        message.setRole(ROLE_USER);
        message.setMessageType(MESSAGE_TYPE_ANSWER);
        message.setContent(content);
        message.setCreateTime(LocalDateTime.now());
        return message;
    }

    private InterviewMessage buildAnalysisMessage(Long sessionId, AnswerAnalysisResult analysis) {
        InterviewMessage message = new InterviewMessage();
        message.setSessionId(sessionId);
        message.setRole(ROLE_AI);
        message.setMessageType(MESSAGE_TYPE_ANALYSIS);
        message.setSkill(analysis.getCurrentSkill());
        message.setLevel(analysis.getCapabilityLevel());
        message.setContent(analysis.getAnswerSummary());
        message.setStructuredData(toJson(analysis, "分析结构化数据"));
        message.setCreateTime(LocalDateTime.now());
        return message;
    }

    private AnswerAnalysisResult parseAnalysis(InterviewMessage message) {
        if (message == null || message.getStructuredData() == null) {
            return new AnswerAnalysisResult();
        }
        try {
            return jsonMapper.readValue(message.getStructuredData(), AnswerAnalysisResult.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("分析消息数据异常", e);
        }
    }

    /**
     * 读取题目消息的结构化元信息（questionType / reason），用于让回答分析知道"这题本来想考什么"。
     *
     * <p>审计 F-09 要求：字段存在则传入，缺失或历史数据不完整时按可空处理——
     * 解析失败不能让整场面试无法提交回答，也不得编造考察意图。
     */
    private QuestionGenerationResult parseQuestionMeta(InterviewMessage message) {
        if (message == null || message.getStructuredData() == null || message.getStructuredData().isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(message.getStructuredData(), QuestionGenerationResult.class);
        } catch (Exception e) {
            log.debug("题目结构化数据解析失败，按缺失处理：messageId={}", message.getId());
            return null;
        }
    }

    private String toJson(Object value, String label) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(label + "序列化失败", e);
        }
    }

    private InterviewSessionVO buildSessionVO(InterviewSession session) {
        InterviewSessionVO vo = new InterviewSessionVO();
        vo.setId(session.getId());
        vo.setUserId(session.getUserId());
        vo.setJdVersionId(session.getJobDescriptionVersionId());
        vo.setResumeId(session.getResumeId());
        vo.setStatus(session.getStatus());
        vo.setCurrentSkill(session.getCurrentSkill());
        vo.setScore(session.getScore());
        vo.setReportStatus(session.getReportStatus());
        vo.setReportErrorMessage(session.getReportErrorMessage());
        vo.setCreateTime(session.getCreateTime());
        vo.setEndTime(session.getEndTime());
        return vo;
    }

    private InterviewMessageVO toMessageVO(InterviewMessage message) {
        InterviewMessageVO vo = new InterviewMessageVO();
        vo.setId(message.getId());
        vo.setSessionId(message.getSessionId());
        vo.setRole(message.getRole());
        vo.setMessageType(message.getMessageType());
        vo.setSkill(message.getSkill());
        vo.setLevel(message.getLevel());
        vo.setContent(message.getContent());
        vo.setStructuredData(parseStructuredData(message.getStructuredData()));
        vo.setCreateTime(message.getCreateTime());
        return vo;
    }

    private JsonNode parseStructuredData(String structuredData) {
        if (structuredData == null || structuredData.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readTree(structuredData);
        } catch (Exception e) {
            return null;
        }
    }

}
