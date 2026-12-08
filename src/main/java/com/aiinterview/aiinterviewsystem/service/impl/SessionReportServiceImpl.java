package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.evaluate.InterviewEvaluationAiService;
import com.aiinterview.aiinterviewsystem.ai.evaluate.dto.ComprehensiveEvaluationResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.entity.AnswerScore;
import com.aiinterview.aiinterviewsystem.entity.InterviewMessage;
import com.aiinterview.aiinterviewsystem.entity.InterviewSession;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.entity.SessionSummary;
import com.aiinterview.aiinterviewsystem.mapper.AnswerScoreMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewMessageMapper;
import com.aiinterview.aiinterviewsystem.mapper.InterviewSessionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.SessionSummaryMapper;
import com.aiinterview.aiinterviewsystem.mapper.UserMapper;
import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import com.aiinterview.aiinterviewsystem.service.SessionReportService;
import com.aiinterview.aiinterviewsystem.service.evaluate.EvaluationAssembler;
import com.aiinterview.aiinterviewsystem.service.evaluate.EvaluationAssembly;
import com.aiinterview.aiinterviewsystem.service.evaluate.EvaluationValidator;
import com.aiinterview.aiinterviewsystem.service.evaluate.ScoreCalculator;
import com.aiinterview.aiinterviewsystem.service.evaluate.WeakPointUpdater;
import com.aiinterview.aiinterviewsystem.service.evaluate.WeaknessSourceResolver;
import com.aiinterview.aiinterviewsystem.service.evaluate.project.ProjectAuthenticityPolicy;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewContextAssembler;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewStateMachine;
import com.aiinterview.aiinterviewsystem.service.interview.InterviewStatus;
import com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageAnalyzer;
import com.aiinterview.aiinterviewsystem.service.interview.coverage.CoverageResult;
import com.aiinterview.aiinterviewsystem.service.interview.skill.SkillIdentityResolver;
import com.aiinterview.aiinterviewsystem.vo.AnswerScoreVO;
import com.aiinterview.aiinterviewsystem.vo.SessionReportStatusVO;
import com.aiinterview.aiinterviewsystem.vo.SessionReportVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;

/**
 * 会话评估报告服务：把"面试过程"转化为"可解释的能力评估结果"。
 *
 * 流程（异步认领 + 幂等 + 任务状态管理）：
 * 1. HTTP 线程：校验会话存在且状态为 END、可评分记录完整（QUESTION/ANSWER/ANALYSIS 配对）；
 * 2. 已有正式报告直接返回（reportStatus=2 + 报告），不重复调用 AI、不重复累计薄弱点；
 * 3. 生成权 CAS（短事务，0/3 → 1）：同一会话并发生成只有一个请求赢得生成权，
 *    未命中按"已有报告 / 正在生成 / 数据不一致"分辨，不把数据不一致误报成生成中；
 * 4. 赢得生成权后提交后台任务（reportGenerationExecutor）并立即返回当前状态（生成中=1）；
 *    提交被拒绝（线程池满载）时通过独立短事务把任务结束为 3，绝不永久停留在生成中；
 * 5. 后台线程：事务外执行一次综合评分调用，完整校验输出（messageId 严格一致、分数范围合法），
 *    再执行项目真实性确定性策略（材料不足 → 中性 5 分占位；verdict 与分数/标签自相矛盾 → 业务校验失败）；
 *    单事务写入 answer_score + session_summary + 定向回填 interview_session.score + 更新薄弱点
 *    + 成功状态 CAS（1 → 2），任一步失败整体回滚；
 * 6. 后台任何终止性失败（AI 失败/输出校验失败/报告持久化失败）都通过独立短事务
 *    把任务结束为 3 + 固定安全摘要；失败状态更新自身异常不覆盖原始业务异常；
 * 7. 并发唯一键冲突兜底：另一请求已完成生成则直接放弃本次落库（正常流程生成权 CAS 已防死）。
 * 8. 进程重启导致的孤儿生成中任务由 {@code OrphanReportTaskRecovery} 定时复位（1 → 3）。
 *
 * 事务边界说明：本服务及 generateReport 无 @Transactional 注解，生产请求路径上
 * 不存在外层事务；默认 REQUIRED 传播的短事务（claim / 成功写入 / 失败更新）各自独立提交。
 * 后台任务的落库事务在独立执行线程上开启，与 HTTP 请求线程完全隔离（含测试事务）。
 * AI 调用期间不持有任何数据库事务。
 */
@Slf4j
@Service
public class SessionReportServiceImpl implements SessionReportService {

    /** AI 已成功、但报告持久化失败时写入业务表的固定摘要 */
    private static final String REPORT_PERSIST_FAILED_SUMMARY = "报告保存失败，请稍后重试";

    private final InterviewSessionMapper interviewSessionMapper;

    private final InterviewMessageMapper interviewMessageMapper;

    private final JobDescriptionVersionMapper jobDescriptionVersionMapper;

    private final JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    private final ResumeAnalysisMapper resumeAnalysisMapper;

    private final SessionSummaryMapper sessionSummaryMapper;

    private final AnswerScoreMapper answerScoreMapper;

    private final InterviewEvaluationAiService evaluationAiService;

    private final AiCallRecorder aiCallRecorder;

    private final EvaluationAssembler evaluationAssembler;

    private final EvaluationValidator evaluationValidator;

    /**
     * 项目真实性确定性策略（审计 F-05）：在 Validator 之后、roundedDimensions 之前执行。
     */
    private final ProjectAuthenticityPolicy projectAuthenticityPolicy;

    private final ScoreCalculator scoreCalculator;

    private final WeakPointUpdater weakPointUpdater;

    /**
     * 弱项来源关联解析器（审计 F11-1）：只接受本场有效三元组对应的 ANALYSIS 消息ID。
     */
    private final WeaknessSourceResolver weaknessSourceResolver;

    /**
     * 技能身份解析器（审计 F11-2）：统一写入边界上计算 skill_identity 与可聚合性。
     */
    private final SkillIdentityResolver skillIdentityResolver;

    /**
     * 用户行锁 Mapper（审计 F11-2 并发协议）：报告事务第一条 SQL 为 SELECT ... FOR UPDATE。
     */
    private final UserMapper userMapper;

    private final InterviewStateMachine stateMachine;

    /**
     * 技能覆盖分析器：报告与面试结束判定共用同一实现，避免"两套覆盖口径"（审计 F-02）。
     */
    private final CoverageAnalyzer coverageAnalyzer;

    private final InterviewContextAssembler contextAssembler;

    private final CurrentUserProvider currentUserProvider;

    private final JsonMapper jsonMapper;

    private final TransactionTemplate transactionTemplate;

    /** 报告生成后台执行器（配置见 ReportGenerationExecutorConfig：生产异步 / 测试可切同步） */
    private final TaskExecutor reportGenerationExecutor;

    public SessionReportServiceImpl(InterviewSessionMapper interviewSessionMapper,
                                    InterviewMessageMapper interviewMessageMapper,
                                    JobDescriptionVersionMapper jobDescriptionVersionMapper,
                                    JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper,
                                    ResumeAnalysisMapper resumeAnalysisMapper,
                                    SessionSummaryMapper sessionSummaryMapper,
                                    AnswerScoreMapper answerScoreMapper,
                                    InterviewEvaluationAiService evaluationAiService,
                                    AiCallRecorder aiCallRecorder,
                                    EvaluationAssembler evaluationAssembler,
                                    EvaluationValidator evaluationValidator,
                                    ProjectAuthenticityPolicy projectAuthenticityPolicy,
                                    ScoreCalculator scoreCalculator,
                                    WeakPointUpdater weakPointUpdater,
                                    WeaknessSourceResolver weaknessSourceResolver,
                                    SkillIdentityResolver skillIdentityResolver,
                                    UserMapper userMapper,
                                    InterviewStateMachine stateMachine,
                                    CoverageAnalyzer coverageAnalyzer,
                                    InterviewContextAssembler contextAssembler,
                                    CurrentUserProvider currentUserProvider,
                                    JsonMapper jsonMapper,
                                    TransactionTemplate transactionTemplate,
                                    TaskExecutor reportGenerationExecutor) {
        this.interviewSessionMapper = interviewSessionMapper;
        this.interviewMessageMapper = interviewMessageMapper;
        this.jobDescriptionVersionMapper = jobDescriptionVersionMapper;
        this.jobDescriptionAnalysisMapper = jobDescriptionAnalysisMapper;
        this.resumeAnalysisMapper = resumeAnalysisMapper;
        this.sessionSummaryMapper = sessionSummaryMapper;
        this.answerScoreMapper = answerScoreMapper;
        this.evaluationAiService = evaluationAiService;
        this.aiCallRecorder = aiCallRecorder;
        this.evaluationAssembler = evaluationAssembler;
        this.evaluationValidator = evaluationValidator;
        this.projectAuthenticityPolicy = projectAuthenticityPolicy;
        this.scoreCalculator = scoreCalculator;
        this.weakPointUpdater = weakPointUpdater;
        this.weaknessSourceResolver = weaknessSourceResolver;
        this.skillIdentityResolver = skillIdentityResolver;
        this.userMapper = userMapper;
        this.stateMachine = stateMachine;
        this.coverageAnalyzer = coverageAnalyzer;
        this.contextAssembler = contextAssembler;
        this.currentUserProvider = currentUserProvider;
        this.jsonMapper = jsonMapper;
        this.transactionTemplate = transactionTemplate;
        this.reportGenerationExecutor = reportGenerationExecutor;
    }

    @Override
    public SessionReportStatusVO generateReport(Long sessionId) {
        InterviewSession session = getSessionOrThrow(sessionId);
        InterviewStatus status = stateMachine.parse(session.getStatus());
        if (status != InterviewStatus.END) {
            throw new IllegalArgumentException("面试尚未结束，无法生成报告（当前状态：" + status + "）");
        }

        // 幂等：已有正式报告直接返回
        SessionSummary existing = findSummary(sessionId);
        if (existing != null) {
            return toStatusVO(sessionId, 2, null, existing);
        }

        // 可评分性校验：QUESTION/ANSWER/ANALYSIS 严格配对
        List<InterviewMessage> messages = interviewMessageMapper.selectList(
                new LambdaQueryWrapper<InterviewMessage>()
                        .eq(InterviewMessage::getSessionId, sessionId)
                        .orderByAsc(InterviewMessage::getId));
        List<EvaluationAssembler.ScoredAnswer> scoredAnswers = evaluationAssembler.extractScoredAnswers(messages);

        // 面试依据：JD 与简历的结构化分析（只读，先于 claim：前置失败不污染任务状态）
        JdAnalysisResult jdAnalysis = loadJdAnalysis(session.getJobDescriptionVersionId());
        ResumeAnalysisResult resumeAnalysis = loadResumeAnalysis(session.getResumeId());

        // 技能覆盖摘要（与结束判定同一口径）：基于有效三元组、只统计 JD 中的 high 技能。
        // 在生成权 claim 之前计算：纯读取、不写库，失败不影响任务状态。
        CoverageResult coverage = coverageAnalyzer.analyze(
                messages, contextAssembler.jdSkillViews(jdAnalysis));

        // 生成权 CAS（短事务）：0未生成/3失败 → 1生成中，同时清空旧错误摘要。
        // 未命中不调用 AI，按"已有报告 / 正在生成 / 数据不一致"分辨。
        Integer claimed = transactionTemplate.execute(statusTx ->
                interviewSessionMapper.claimReportGeneration(session.getId(), LocalDateTime.now()));
        if (claimed == null || claimed != 1) {
            return resolveClaimMiss(sessionId);
        }

        // 组装后台任务入参（同步、快速）：AI 评分 + 输出业务校验 + 单事务落库
        // 全部在独立线程执行，HTTP 请求线程不等待模型完成。
        // 项目材料与材料状态由同一次组装产出（审计 F-05），状态不进入模型可见的评分 DTO。
        EvaluationAssembly assembly = evaluationAssembler.buildEvaluationInput(
                scoredAnswers, jdAnalysis, resumeAnalysis);
        Set<Long> expectedIds = scoredAnswers.stream()
                .map(EvaluationAssembler.ScoredAnswer::messageId)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Set<String> sessionSkills = scoredAnswers.stream()
                .map(EvaluationAssembler.ScoredAnswer::skill)
                .filter(skill -> skill != null && !skill.isBlank())
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));

        // 提交后台任务：提交被拒绝（线程池满载）必须把任务结束为 3 + 固定安全摘要，
        // 绝不静默丢弃导致状态永久停留在生成中。
        try {
            reportGenerationExecutor.execute(() -> runReportGeneration(
                    session.getId(), session.getUserId(), assembly, scoredAnswers, expectedIds, sessionSkills,
                    coverage));
        } catch (RejectedExecutionException e) {
            log.error("报告生成任务提交失败（执行器拒绝），sessionId={}", session.getId(), e);
            endReportAsFailed(session.getId(), reportSafeSummary(AiErrorType.UNEXPECTED));
            throw new IllegalStateException("报告生成任务提交失败，请稍后重试");
        }

        // 返回当前真实状态：生产异步路径为 1（生成中）；
        // 同步执行器（测试）下任务已在请求线程内完成，可能已到达 2/3。
        InterviewSession fresh = interviewSessionMapper.selectById(session.getId());
        if (fresh == null) {
            throw new IllegalStateException("面试会话不存在，sessionId=" + session.getId());
        }
        return readReportStatus(fresh);
    }

    /**
     * 后台报告生成任务（独立线程执行）：
     * AI 综合评分（事务外，失败零写入，可安全重试）→ 单事务落库
     * （评分/报告/会话总分/薄弱点/成功 CAS，任一步失败整体回滚）→
     * 终止性失败由独立短事务结束为 3 + 固定安全摘要。
     * 唯一日志记录点：AI 调用 + 输出业务校验（messageId 一致性等）在同一记录段内，
     * 成功在全部校验通过后记录；失败按 attempted 语义记录。
     * 本方法吞掉自身异常：结果通过 report_status 暴露，由前端轮询获取。
     */
    private void runReportGeneration(Long sessionId, Long userId,
                                     EvaluationAssembly assembly,
                                     List<EvaluationAssembler.ScoredAnswer> scoredAnswers,
                                     Set<Long> expectedIds,
                                     Set<String> sessionSkills,
                                     CoverageResult coverage) {
        LocalDateTime aiStartTime = LocalDateTime.now();
        AiResult<ComprehensiveEvaluationResult> outcome = null;
        List<ComprehensiveEvaluationResult.SkillPerformanceItem> skillPerformance;
        try {
            outcome = evaluationAiService.evaluate(assembly.input());
            skillPerformance = evaluationValidator.validateAndNormalize(outcome.content(), expectedIds, sessionSkills);
            // 项目真实性确定性策略（审计 F-05）：必须紧跟 Validator、先于 roundedDimensions。
            // materialStatus 由同一请求线程的组装阶段带入，不在此处重新查询简历。
            projectAuthenticityPolicy.apply(outcome.content(), assembly.materialStatus());
        } catch (AiServiceException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_EVALUATION, userId,
                    AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId, e, outcome, aiStartTime);
            endReportAsFailed(sessionId, reportSafeSummary(e.getErrorType()));
            if (e.getErrorType() == AiErrorType.JSON_PARSE) {
                // 解析失败 cause 可能携带响应片段；安全诊断字段已由 AiResponseParser 输出，此处不再打印异常链
                log.warn("报告生成失败（AI 错误），sessionId={}，errorType={}", sessionId, e.getErrorType());
            } else {
                log.warn("报告生成失败（AI 错误），sessionId={}，errorType={}", sessionId, e.getErrorType(), e);
            }
            return;
        } catch (RuntimeException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_EVALUATION, userId,
                    AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId,
                    AiErrorType.UNEXPECTED, e, outcome, aiStartTime);
            endReportAsFailed(sessionId, reportSafeSummary(AiErrorType.UNEXPECTED));
            log.error("报告生成失败（未预期异常），sessionId={}", sessionId, e);
            return;
        }
        aiCallRecorder.recordSuccess(AiCallRecorder.SCENE_EVALUATION, userId,
                AiCallRecorder.BUSINESS_TYPE_INTERVIEW_SESSION, sessionId, outcome.call(), aiStartTime);
        ComprehensiveEvaluationResult result = outcome.content();

        // 弱项来源关联（F11-1）：expectedIds 即本场有效 QUESTION→ANSWER→ANALYSIS 链路
        // 对应的 ANALYSIS 消息ID 全集（且每条都会在本事务内写入 answer_score）。
        // 解析器只保留该集合内的 ID，跨用户/跨 session/链路不完整/无评分的来源一律剔除；
        // 解析异常已在解析器内部降级为空列表，绝不会导致报告失败。
        List<WeaknessSourceResolver.ResolvedWeaknessSource> weaknessSources =
                weaknessSourceResolver.resolve(result.getWeaknessSources(), expectedIds);

        // 后端权威计算：维度分舍入到 1 位小数 → 总分 2 位小数
        ComprehensiveEvaluationResult.DimensionScores dims = roundedDimensions(result.getDimensionScores());
        BigDecimal totalScore = scoreCalculator.totalScore(dims);
        Map<Long, ComprehensiveEvaluationResult.AnswerScoreItem> itemByMessageId = result.getAnswerScores().stream()
                .collect(java.util.stream.Collectors.toMap(
                        ComprehensiveEvaluationResult.AnswerScoreItem::getMessageId, item -> item));
        Map<Long, BigDecimal> roundedAnswerScore = new LinkedHashMap<>();
        for (EvaluationAssembler.ScoredAnswer scored : scoredAnswers) {
            ComprehensiveEvaluationResult.AnswerScoreItem item = itemByMessageId.get(scored.messageId());
            roundedAnswerScore.put(scored.messageId(), scoreCalculator.roundScore(item.getScore()));
        }
        Map<String, BigDecimal> skillScores = aggregateSkillScores(scoredAnswers, roundedAnswerScore);

        // 单事务写入：报告/评分/会话总分/薄弱点/成功状态 CAS 同事务提交。
        // AI 已成功但持久化失败：保留成功日志、不新增失败日志；
        // 业务事务已回滚并退出后，独立短事务把任务结束为 3（保存失败摘要）。
        try {
            transactionTemplate.execute(statusTx -> persistReport(
                    sessionId, userId, scoredAnswers, itemByMessageId, roundedAnswerScore, skillScores,
                    skillPerformance, dims, totalScore, result, coverage, weaknessSources));
        } catch (DuplicateKeyException e) {
            // 并发竞争兜底（正常流程生成权 CAS 已防死同会话双写）：另一请求已完成生成，
            // 直接放弃本次落库；仍无报告则按持久化失败结束任务
            SessionSummary concurrent = findSummary(sessionId);
            if (concurrent != null) {
                log.info("报告已被并发请求生成完成，放弃本次落库，sessionId={}", sessionId);
                return;
            }
            log.error("报告持久化失败（唯一键冲突），sessionId={}", sessionId, e);
            endReportAsFailed(sessionId, REPORT_PERSIST_FAILED_SUMMARY);
        } catch (RuntimeException e) {
            log.error("报告持久化失败，sessionId={}", sessionId, e);
            endReportAsFailed(sessionId, REPORT_PERSIST_FAILED_SUMMARY);
        }
    }

    @Override
    public SessionReportStatusVO getReportStatus(Long sessionId) {
        return readReportStatus(getSessionOrThrow(sessionId));
    }

    /**
     * 读取报告任务当前状态（会话归属已由调用方校验）：
     * 2 → 携带完整报告（报告记录缺失属数据异常，按 500 处理）；
     * 3 → 携带固定安全摘要；0/1 → 仅返回状态。
     */
    private SessionReportStatusVO readReportStatus(InterviewSession session) {
        Integer reportStatus = session.getReportStatus();
        int statusValue = reportStatus == null ? 0 : reportStatus;
        if (statusValue == 2) {
            SessionSummary summary = findSummary(session.getId());
            if (summary == null) {
                throw new IllegalStateException("报告状态数据异常，sessionId=" + session.getId() + "，reportStatus=2");
            }
            return toStatusVO(session.getId(), 2, null, summary);
        }
        return toStatusVO(session.getId(), statusValue, session.getReportErrorMessage(), null);
    }

    private SessionReportStatusVO toStatusVO(Long sessionId, int reportStatus,
                                             @Nullable String reportErrorMessage,
                                             @Nullable SessionSummary summary) {
        SessionReportStatusVO vo = new SessionReportStatusVO();
        vo.setSessionId(sessionId);
        vo.setReportStatus(reportStatus);
        vo.setReportErrorMessage(reportErrorMessage);
        if (summary != null) {
            vo.setReport(toReportVO(summary));
        }
        return vo;
    }

    @Override
    public SessionReportVO getReport(Long sessionId) {
        getSessionOrThrow(sessionId);
        SessionSummary summary = findSummary(sessionId);
        if (summary == null) {
            throw new IllegalArgumentException("该会话尚未生成报告，请先调用报告生成接口");
        }
        return toReportVO(summary);
    }

    @Override
    public List<AnswerScoreVO> getScores(Long sessionId) {
        getSessionOrThrow(sessionId);
        return answerScoreMapper.selectList(
                        new LambdaQueryWrapper<AnswerScore>()
                                .eq(AnswerScore::getSessionId, sessionId)
                                .orderByAsc(AnswerScore::getMessageId))
                .stream()
                .map(this::toScoreVO)
                .toList();
    }

    // ==================== 持久化（单事务） ====================

    private SessionReportVO persistReport(Long sessionId,
                                          Long userId,
                                          List<EvaluationAssembler.ScoredAnswer> scoredAnswers,
                                          Map<Long, ComprehensiveEvaluationResult.AnswerScoreItem> itemByMessageId,
                                          Map<Long, BigDecimal> roundedAnswerScore,
                                          Map<String, BigDecimal> skillScores,
                                          List<ComprehensiveEvaluationResult.SkillPerformanceItem> skillPerformance,
                                          ComprehensiveEvaluationResult.DimensionScores dims,
                                          BigDecimal totalScore,
                                          ComprehensiveEvaluationResult result,
                                          CoverageResult coverage,
                                          List<WeaknessSourceResolver.ResolvedWeaknessSource> weaknessSources) {
        // 0. 并发协议（审计 F11-2）：同一用户的报告写入事务串行化。
        //    必须是本事务的第一条 SQL，且在任何业务 SQL 与 LocalDateTime.now() 之前；
        //    锁持有到事务提交，不同用户使用不同行、互不阻塞。
        Long lockedUserId = userMapper.selectIdForUpdate(userId);
        if (lockedUserId == null) {
            throw new IllegalStateException("报告归属用户不存在，userId=" + userId);
        }
        LocalDateTime now = LocalDateTime.now();

        // 1. 单题评分落库（(session_id, message_id) 唯一）
        //    统一写入边界计算 skill_identity 与 aggregation_state：
        //    - 身份有效 → PENDING（等待本事务内的周期归属）
        //    - 无法规范化 / 超长 → EXCLUDED（保留原始 skill 与评分，不参与任何后续聚合，永久不可重新纳入）
        //    历史记录（aggregation_state 为 NULL）不在此路径产生，也永不被回填。
        Set<String> skillIdentities = new LinkedHashSet<>();
        for (EvaluationAssembler.ScoredAnswer scored : scoredAnswers) {
            ComprehensiveEvaluationResult.AnswerScoreItem item = itemByMessageId.get(scored.messageId());
            SkillIdentityResolver.ResolvedSkillIdentity identity = skillIdentityResolver.resolve(scored.skill());
            AnswerScore entity = new AnswerScore();
            entity.setSessionId(sessionId);
            entity.setUserId(userId);
            entity.setMessageId(scored.messageId());
            entity.setSkill(scored.skill());
            entity.setSkillIdentity(identity.identity());
            entity.setAggregationState(identity.accepted()
                    ? AnswerScore.AGGREGATION_PENDING
                    : AnswerScore.AGGREGATION_EXCLUDED);
            entity.setWeakPointId(null);
            entity.setCapabilityLevel(scored.capabilityLevel() != null
                    ? scored.capabilityLevel() : scored.questionLevel());
            entity.setScore(roundedAnswerScore.get(scored.messageId()));
            entity.setConfidence(item.getConfidence().setScale(3, RoundingMode.HALF_UP));
            entity.setReasoning(item.getReasoning());
            entity.setStrengths(toJson(item.getStrengths() == null ? List.of() : item.getStrengths()));
            entity.setWeaknesses(toJson(item.getWeaknesses() == null ? List.of() : item.getWeaknesses()));
            entity.setEvidence(toJson(item.getEvidence() == null ? List.of() : item.getEvidence()));
            entity.setCreateTime(now);
            answerScoreMapper.insert(entity);
            if (identity.accepted()) {
                skillIdentities.add(identity.identity());
            } else {
                // 结构化 WARN：评分正常保存、报告正常保存，但该评分不参与聚合
                log.warn("评分未纳入薄弱点聚合：scoreId={}，sessionId={}，rawSkill={}，reason={}",
                        entity.getId(), sessionId, scored.skill(), identity.exclusionReason());
            }
        }

        // 2. 会话报告落库（session_id 唯一）
        SessionSummary summary = new SessionSummary();
        summary.setSessionId(sessionId);
        summary.setUserId(userId);
        summary.setTotalScore(totalScore);
        summary.setTechnicalDepthScore(dims.getTechnicalDepth().getScore());
        summary.setProblemSolvingScore(dims.getProblemSolving().getScore());
        summary.setProjectAuthenticityScore(dims.getProjectAuthenticity().getScore());
        summary.setCommunicationScore(dims.getCommunication().getScore());
        summary.setJdFitScore(dims.getJdFit().getScore());
        summary.setDimensionExplanations(toJson(dimensionExplanations(result.getDimensionScores())));
        summary.setSkillPerformance(toJson(buildSkillPerformanceJson(skillPerformance, skillScores)));
        // JD 匹配分统一为五维度中的 jdFit（后端权威），评语采用 AI 的 jdMatch.comment
        summary.setJdMatch(toJson(Map.of(
                "score", dims.getJdFit().getScore(),
                "comment", result.getJdMatch().getComment() == null ? "" : result.getJdMatch().getComment())));
        summary.setOverallComment(result.getOverallComment());
        summary.setStrengths(toJson(result.getStrengths()));
        summary.setWeaknesses(toJson(result.getWeaknesses()));
        summary.setSuggestions(toJson(result.getSuggestions()));
        summary.setEvidenceRefs(toJson(scoredAnswers.stream().map(EvaluationAssembler.ScoredAnswer::messageId).toList()));
        // 技能覆盖摘要：与结束判定同一口径（有效三元组 + 只统计 high）。
        // 注意：这是"考察覆盖"，不是"能力掌握"——INSUFFICIENT 的回答同样计入覆盖，
        // 后端不新增任何掌握标记，也不改写 AI 给出的 confidence（审计 F-04 / 决策 D-02）。
        summary.setCoverageSummary(toJson(coverageJson(coverage)));
        // 弱项来源关联（F11-1）：新报告始终写入该列（无有效来源时为 []），
        // 与历史报告的 NULL（未记录）语义区分；序列化失败降级为 []，不阻断报告保存。
        summary.setWeaknessSources(toJsonWeaknessSources(weaknessSources));
        summary.setCreateTime(now);
        summary.setUpdateTime(now);
        sessionSummaryMapper.insert(summary);

        // 3. 定向回填 interview_session.score（与报告总分一致）。
        //    显式不用 updateById(session)：旧实体携带生成权抢占前的 report_status=0，
        //    整行更新会把数据库中的生成中状态覆盖回 0，导致成功 CAS 恒失败。
        interviewSessionMapper.updateScore(sessionId, totalScore, now);

        // 4. 更新薄弱点（审计 F11-2）：只处理本次写入的 PENDING 评分，
        //    按统一技能身份逐条状态机（id ASC）；历史 legacy 评分与 weak_point 永不参与。
        weakPointUpdater.updateForIdentities(userId, skillIdentities);

        // 5. 成功状态 CAS：仅 1 → 2（生成权已在 AI 调用前获取）。
        //    未命中说明状态被并发改变，抛异常让本事务整体回滚，
        //    不留"已有报告但状态未更新"的半成品。
        int updated = interviewSessionMapper.markReportSuccess(sessionId, now);
        if (updated != 1) {
            throw new IllegalStateException("报告状态更新失败，sessionId=" + sessionId);
        }

        return toReportVO(summary);
    }

    // ==================== 计算辅助 ====================

    private ComprehensiveEvaluationResult.DimensionScores roundedDimensions(
            ComprehensiveEvaluationResult.DimensionScores source) {
        ComprehensiveEvaluationResult.DimensionScores dims = new ComprehensiveEvaluationResult.DimensionScores();
        dims.setTechnicalDepth(roundedDimension(source.getTechnicalDepth()));
        dims.setProblemSolving(roundedDimension(source.getProblemSolving()));
        dims.setProjectAuthenticity(roundedDimension(source.getProjectAuthenticity()));
        dims.setCommunication(roundedDimension(source.getCommunication()));
        dims.setJdFit(roundedDimension(source.getJdFit()));
        return dims;
    }

    private ComprehensiveEvaluationResult.DimensionItem roundedDimension(
            ComprehensiveEvaluationResult.DimensionItem source) {
        ComprehensiveEvaluationResult.DimensionItem item = new ComprehensiveEvaluationResult.DimensionItem();
        item.setScore(scoreCalculator.roundScore(source.getScore()));
        item.setExplanation(source.getExplanation());
        return item;
    }

    /**
     * 技能分聚合（可复算）：该技能全部单题分（已舍入）的算术平均，保留 1 位小数。
     */
    private Map<String, BigDecimal> aggregateSkillScores(List<EvaluationAssembler.ScoredAnswer> scoredAnswers,
                                                         Map<Long, BigDecimal> roundedAnswerScore) {
        Map<String, List<BigDecimal>> bySkill = new LinkedHashMap<>();
        for (EvaluationAssembler.ScoredAnswer scored : scoredAnswers) {
            bySkill.computeIfAbsent(scored.skill(), k -> new ArrayList<>())
                    .add(roundedAnswerScore.get(scored.messageId()));
        }
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        bySkill.forEach((skill, scores) -> result.put(skill, scoreCalculator.skillScore(scores)));
        return result;
    }

    private List<Map<String, Object>> buildSkillPerformanceJson(
            List<ComprehensiveEvaluationResult.SkillPerformanceItem> skillPerformance,
            Map<String, BigDecimal> skillScores) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ComprehensiveEvaluationResult.SkillPerformanceItem item : skillPerformance) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("skill", item.getSkill());
            map.put("score", skillScores.get(item.getSkill()));
            map.put("comment", item.getComment() == null ? "" : item.getComment());
            list.add(map);
        }
        return list;
    }

    /**
     * 覆盖摘要的落库结构（键名与 SessionReportVO.CoverageVO 一致，前后端同一契约）。
     */
    private Map<String, Object> coverageJson(CoverageResult coverage) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("requiredHighSkills", coverage.requiredHighSkills());
        map.put("coveredHighSkills", coverage.coveredHighSkills());
        map.put("uncoveredHighSkills", coverage.uncoveredHighSkills());
        map.put("coveredSkills", coverage.coveredSkills());
        map.put("validAnswerCount", coverage.validAnswerCount());
        map.put("complete", coverage.complete());
        return map;
    }

    private Map<String, String> dimensionExplanations(ComprehensiveEvaluationResult.DimensionScores dims) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("technicalDepth", dims.getTechnicalDepth().getExplanation());
        map.put("problemSolving", dims.getProblemSolving().getExplanation());
        map.put("projectAuthenticity", dims.getProjectAuthenticity().getExplanation());
        map.put("communication", dims.getCommunication().getExplanation());
        map.put("jdFit", dims.getJdFit().getExplanation());
        return map;
    }

    // ==================== 查询与转换 ====================

    private InterviewSession getSessionOrThrow(Long sessionId) {
        // 归属校验：id + 当前用户，他人会话一律视为不存在。
        // 生成/查询/scores 三个入口共用，校验先于 AI 调用、报告写库与薄弱点更新。
        InterviewSession session = interviewSessionMapper.selectOne(
                new LambdaQueryWrapper<InterviewSession>()
                        .eq(InterviewSession::getId, sessionId)
                        .eq(InterviewSession::getUserId, currentUserProvider.getCurrentUserId()));
        if (session == null) {
            throw new IllegalArgumentException("面试会话不存在");
        }
        return session;
    }

    private SessionSummary findSummary(Long sessionId) {
        return sessionSummaryMapper.selectOne(
                new LambdaQueryWrapper<SessionSummary>()
                        .eq(SessionSummary::getSessionId, sessionId));
    }

    /**
     * 生成权 CAS 未命中后的分辨（会话归属已由入口校验，此处按 id 重读安全）：
     * 先查报告——已存在说明赢家已完成，直接返回（不把已完成误报成"正在生成"）；
     * 仍无报告时按 report_status 分辨：1 生成中（返回真实当前状态，不重复执行 AI 评分）、
     * 2 数据不一致（异常）、其他（异常）。
     */
    private SessionReportStatusVO resolveClaimMiss(Long sessionId) {
        SessionSummary existing = findSummary(sessionId);
        if (existing != null) {
            return toStatusVO(sessionId, 2, null, existing);
        }
        InterviewSession session = interviewSessionMapper.selectById(sessionId);
        Integer reportStatus = session == null ? null : session.getReportStatus();
        if (Integer.valueOf(1).equals(reportStatus)) {
            return toStatusVO(sessionId, 1, null, null);
        }
        throw new IllegalStateException("报告状态数据异常，sessionId=" + sessionId + "，reportStatus=" + reportStatus);
    }

    /**
     * 尝试把报告任务从 1 结束为 3 并写入固定安全摘要（CAS，独立短事务）。
     * 仅当当前状态仍为 1 时生效；未命中说明状态已被并发改变，仅告警不覆盖。
     * 更新本身失败只记录服务端错误，不吞掉原始业务异常（调用方继续向上抛出）。
     *
     * 事务边界说明：本方法只在两种位置被调用——AI 失败路径（从未开启事务）与
     * 报告业务事务已回滚并退出之后（catch 执行时无活跃事务）；
     * 配合本服务无 @Transactional 注解，默认 REQUIRED 的短事务在生产调用链上独立提交
     * （与 Task 4-2/4-3 同模式；若调用方存在事务则 REQUIRED 会加入调用方事务，不独立提交）。
     */
    private void endReportAsFailed(Long sessionId, String safeSummary) {
        try {
            Integer updated = transactionTemplate.execute(statusTx ->
                    interviewSessionMapper.markReportFailed(sessionId, safeSummary, LocalDateTime.now()));
            if (updated == null || updated != 1) {
                log.warn("报告失败状态更新 CAS 未命中，sessionId={}", sessionId);
            }
        } catch (RuntimeException e) {
            log.error("报告失败状态更新异常，sessionId={}", sessionId, e);
        }
    }

    /**
     * 报告场景固定安全摘要（面向用户，允许写入业务表）。
     * 仅本服务内部使用：不修改共享 AiErrorType，JD/简历场景文案保持不变。
     * 固定文案，绝不携带异常原文、堆栈、API 响应或配置信息。
     */
    private static String reportSafeSummary(@Nullable AiErrorType errorType) {
        if (errorType == null) {
            return "报告生成失败，请稍后重试";
        }
        return switch (errorType) {
            case PROVIDER_CONFIG -> "AI 服务未配置，请联系管理员检查配置";
            case TIMEOUT_NETWORK -> "AI 服务连接超时，请稍后重试";
            case API_ERROR -> "AI 服务调用失败，请稍后重试";
            case EMPTY_RESPONSE -> "AI 返回了空结果，请重试";
            case JSON_PARSE -> "AI 返回内容格式异常，请重试";
            case STRUCTURE_INVALID -> "AI 评分结果结构不完整，请重试";
            case BUSINESS_VALIDATION -> "AI 评分结果未通过校验，请重试";
            case BUDGET_EXCEEDED -> "AI 调用预算已耗尽，请联系管理员";
            case UNEXPECTED -> "报告生成失败，请稍后重试";
        };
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
            throw new IllegalArgumentException("该JD尚未完成AI解析");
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
            throw new IllegalArgumentException("该简历尚未完成AI解析");
        }
        try {
            return jsonMapper.readValue(analysis.getAnalysisResult(), ResumeAnalysisResult.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("简历分析结果数据异常", e);
        }
    }

    private SessionReportVO toReportVO(SessionSummary summary) {
        SessionReportVO vo = new SessionReportVO();
        vo.setSessionId(summary.getSessionId());
        vo.setUserId(summary.getUserId());
        vo.setTotalScore(summary.getTotalScore());

        Map<String, String> explanations = parseStringMap(summary.getDimensionExplanations());
        vo.setDimensionScores(List.of(
                buildDimensionVO("technicalDepth", summary.getTechnicalDepthScore(), explanations),
                buildDimensionVO("problemSolving", summary.getProblemSolvingScore(), explanations),
                buildDimensionVO("projectAuthenticity", summary.getProjectAuthenticityScore(), explanations),
                buildDimensionVO("communication", summary.getCommunicationScore(), explanations),
                buildDimensionVO("jdFit", summary.getJdFitScore(), explanations)));

        vo.setSkillPerformance(parseSkillPerformance(summary.getSkillPerformance()));

        SessionReportVO.JdMatchVO jdMatch = new SessionReportVO.JdMatchVO();
        jdMatch.setScore(summary.getJdFitScore());
        JsonNode jdMatchNode = parse(summary.getJdMatch());
        if (jdMatchNode != null && jdMatchNode.has("comment")) {
            jdMatch.setComment(jdMatchNode.get("comment").asText());
        }
        vo.setJdMatch(jdMatch);

        vo.setOverallComment(summary.getOverallComment());
        vo.setStrengths(parseStringArray(summary.getStrengths()));
        vo.setWeaknesses(parseStringArray(summary.getWeaknesses()));
        vo.setSuggestions(parseStringArray(summary.getSuggestions()));
        vo.setEvidenceRefs(parseLongArray(summary.getEvidenceRefs()));
        // 历史报告（coverage_summary 上线前生成）保持 null：前端必须显示"历史报告未记录"，
        // 绝不能把"没有记录"渲染成"覆盖完整"。
        vo.setCoverage(parseCoverage(summary.getCoverageSummary()));
        // 弱项来源关联（F11-1）：列值为 NULL 表示历史报告未记录 → 返回 null；
        // 新报告的 [] 表示"已记录但无有效来源"，两者不可混用。
        vo.setWeaknessSources(parseWeaknessSources(summary.getWeaknessSources()));
        vo.setCreateTime(summary.getCreateTime());
        vo.setUpdateTime(summary.getUpdateTime());
        return vo;
    }

    private SessionReportVO.DimensionScoreVO buildDimensionVO(String key, BigDecimal score,
                                                              Map<String, String> explanations) {
        SessionReportVO.DimensionScoreVO vo = new SessionReportVO.DimensionScoreVO();
        vo.setDimension(key);
        vo.setScore(score);
        vo.setExplanation(explanations.getOrDefault(key, ""));
        return vo;
    }

    /**
     * 解析覆盖摘要。JSON 缺失/损坏时返回 null（与"历史报告未记录"同一语义），
     * 不抛异常：报告主体可用性优先，覆盖摘要缺失不应让整个报告接口失败。
     */
    private SessionReportVO.CoverageVO parseCoverage(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isObject()) {
            return null;
        }
        SessionReportVO.CoverageVO vo = new SessionReportVO.CoverageVO();
        vo.setRequiredHighSkills(parseStringArrayField(node, "requiredHighSkills"));
        vo.setCoveredHighSkills(parseStringArrayField(node, "coveredHighSkills"));
        vo.setUncoveredHighSkills(parseStringArrayField(node, "uncoveredHighSkills"));
        vo.setCoveredSkills(parseStringArrayField(node, "coveredSkills"));
        if (node.has("validAnswerCount") && node.get("validAnswerCount").isNumber()) {
            vo.setValidAnswerCount(node.get("validAnswerCount").asInt());
        }
        if (node.has("complete") && node.get("complete").isBoolean()) {
            vo.setComplete(node.get("complete").asBoolean());
        }
        return vo;
    }

    /**
     * 解析弱项来源关联（F11-1）。列值为 NULL/损坏时返回 null（历史报告未记录），
     * 不抛异常：来源数据缺失不应让整个报告接口失败。
     */
    private List<SessionReportVO.WeaknessSourceVO> parseWeaknessSources(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isArray()) {
            return null;
        }
        List<SessionReportVO.WeaknessSourceVO> list = new ArrayList<>();
        node.forEach(item -> {
            if (!item.isObject()) {
                return;
            }
            String weakness = item.has("weakness") && item.get("weakness").isTextual()
                    ? item.get("weakness").asText() : null;
            if (weakness == null || weakness.isBlank()) {
                return;
            }
            List<Long> ids = new ArrayList<>();
            JsonNode idsNode = item.get("sourceMessageIds");
            if (idsNode != null && idsNode.isArray()) {
                idsNode.forEach(idNode -> {
                    if (idNode.isNumber()) {
                        ids.add(idNode.asLong());
                    }
                });
            }
            if (ids.isEmpty()) {
                return;
            }
            SessionReportVO.WeaknessSourceVO vo = new SessionReportVO.WeaknessSourceVO();
            vo.setWeakness(weakness);
            vo.setSourceMessageIds(List.copyOf(ids));
            list.add(vo);
        });
        return List.copyOf(list);
    }

    private List<String> parseStringArrayField(JsonNode node, String field) {
        List<String> list = new ArrayList<>();
        JsonNode array = node.get(field);
        if (array == null || !array.isArray()) {
            return list;
        }
        array.forEach(item -> {
            if (item.isTextual()) {
                list.add(item.asText());
            }
        });
        return list;
    }

    private List<SessionReportVO.SkillPerformanceVO> parseSkillPerformance(String json) {
        List<SessionReportVO.SkillPerformanceVO> list = new ArrayList<>();
        JsonNode node = parse(json);
        if (node == null || !node.isArray()) {
            return list;
        }
        node.forEach(item -> {
            SessionReportVO.SkillPerformanceVO vo = new SessionReportVO.SkillPerformanceVO();
            vo.setSkill(item.has("skill") && item.get("skill").isTextual() ? item.get("skill").asText() : null);
            if (item.has("score") && item.get("score").isNumber()) {
                vo.setScore(item.get("score").decimalValue());
            }
            vo.setComment(item.has("comment") && item.get("comment").isTextual() ? item.get("comment").asText() : "");
            list.add(vo);
        });
        return list;
    }

    private AnswerScoreVO toScoreVO(AnswerScore entity) {
        AnswerScoreVO vo = new AnswerScoreVO();
        vo.setId(entity.getId());
        vo.setSessionId(entity.getSessionId());
        vo.setMessageId(entity.getMessageId());
        vo.setSkill(entity.getSkill());
        vo.setCapabilityLevel(entity.getCapabilityLevel());
        vo.setScore(entity.getScore());
        vo.setConfidence(entity.getConfidence());
        vo.setReasoning(entity.getReasoning());
        vo.setStrengths(parseStringArray(entity.getStrengths()));
        vo.setWeaknesses(parseStringArray(entity.getWeaknesses()));
        vo.setEvidence(parseStringArray(entity.getEvidence()));
        vo.setCreateTime(entity.getCreateTime());
        return vo;
    }

    // ==================== JSON 辅助 ====================

    private String toJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("报告数据序列化失败", e);
        }
    }

    /**
     * 弱项来源序列化（F11-1）：失败时降级为空数组 {@code []}，绝不阻断报告保存。
     * 新报告始终写入该列，与历史报告的 NULL（未记录）区分。
     */
    private String toJsonWeaknessSources(List<WeaknessSourceResolver.ResolvedWeaknessSource> sources) {
        try {
            return jsonMapper.writeValueAsString(sources);
        } catch (Exception e) {
            log.warn("弱项来源序列化失败，已降级为空数组", e);
            return "[]";
        }
    }

    private JsonNode parse(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> parseStringArray(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        node.forEach(item -> {
            if (item.isTextual()) {
                values.add(item.asText());
            }
        });
        return values;
    }

    private List<Long> parseLongArray(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<Long> values = new ArrayList<>();
        node.forEach(item -> {
            if (item.isNumber()) {
                values.add(item.asLong());
            }
        });
        return values;
    }

    private Map<String, String> parseStringMap(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, String> map = new LinkedHashMap<>();
        node.propertyNames().forEach(key -> map.put(key, node.get(key).asText()));
        return map;
    }

}
