package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.dto.JdAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.jd.JdAnalysisAiService;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.dto.CreateJobDescriptionDTO;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionAnalysis;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import com.aiinterview.aiinterviewsystem.service.JobDescriptionService;
import com.aiinterview.aiinterviewsystem.vo.JobDescriptionAnalysisVO;
import com.aiinterview.aiinterviewsystem.vo.JobDescriptionVO;
import com.aiinterview.aiinterviewsystem.vo.JobDescriptionVersionVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class JobDescriptionServiceImpl implements JobDescriptionService {

    /** AI 已成功、但分析结果持久化失败时写入业务表的固定摘要 */
    private static final String PERSIST_FAILED_SUMMARY = "解析结果保存失败，请稍后重试";

    private final JobDescriptionMapper jobDescriptionMapper;

    private final JobDescriptionVersionMapper jobDescriptionVersionMapper;

    private final JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper;

    private final JdAnalysisAiService jdAnalysisAiService;

    private final AiCallRecorder aiCallRecorder;

    private final CurrentUserProvider currentUserProvider;

    private final JsonMapper jsonMapper;

    private final TransactionTemplate transactionTemplate;

    public JobDescriptionServiceImpl(JobDescriptionMapper jobDescriptionMapper,
                                     JobDescriptionVersionMapper jobDescriptionVersionMapper,
                                     JobDescriptionAnalysisMapper jobDescriptionAnalysisMapper,
                                     JdAnalysisAiService jdAnalysisAiService,
                                     AiCallRecorder aiCallRecorder,
                                     CurrentUserProvider currentUserProvider,
                                     JsonMapper jsonMapper,
                                     TransactionTemplate transactionTemplate) {
        this.jobDescriptionMapper = jobDescriptionMapper;
        this.jobDescriptionVersionMapper = jobDescriptionVersionMapper;
        this.jobDescriptionAnalysisMapper = jobDescriptionAnalysisMapper;
        this.jdAnalysisAiService = jdAnalysisAiService;
        this.aiCallRecorder = aiCallRecorder;
        this.currentUserProvider = currentUserProvider;
        this.jsonMapper = jsonMapper;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public JobDescriptionVO createJobDescription(CreateJobDescriptionDTO createJobDescriptionDTO) {
        LocalDateTime now = LocalDateTime.now();
        JobDescription jobDescription = new JobDescription();
        // 归属用户由认证上下文决定，客户端无法指定
        jobDescription.setUserId(currentUserProvider.getCurrentUserId());
        // deleted 不设置，插入时省略该列，由数据库默认值 0 填充
        jobDescription.setCreateTime(now);
        jobDescription.setUpdateTime(now);
        jobDescriptionMapper.insert(jobDescription);

        JobDescriptionVersion version = new JobDescriptionVersion();
        version.setJobDescriptionId(jobDescription.getId());
        // 首个版本固定为 1，后续版本管理属于后续阶段
        version.setVersion(1);
        version.setTitle(createJobDescriptionDTO.getTitle());
        version.setContent(createJobDescriptionDTO.getContent());
        // 新建版本必然是待解析状态，显式设置 0，与数据库默认值保持一致
        version.setStatus(0);
        version.setCreateTime(now);
        version.setUpdateTime(now);
        jobDescriptionVersionMapper.insert(version);

        return buildVO(jobDescription, version);
    }

    @Override
    public JobDescriptionVO getJobDescription(Long id) {
        // 归属校验：查询条件包含 id + 当前用户，他人数据一律视为不存在
        JobDescription jobDescription = findByIdOrThrow(id);
        return buildVO(jobDescription, findLatestVersion(id));
    }

    @Override
    public List<JobDescriptionVO> listJobDescriptions() {
        Long userId = currentUserProvider.getCurrentUserId();
        List<JobDescription> jobDescriptions = jobDescriptionMapper.selectList(
                new LambdaQueryWrapper<JobDescription>()
                        .eq(JobDescription::getUserId, userId)
                        .eq(JobDescription::getDeleted, 0)
                        .orderByDesc(JobDescription::getId));
        if (jobDescriptions.isEmpty()) {
            return Collections.emptyList();
        }
        // 一次性查出所有相关的最新版本，避免逐条查询
        List<Long> jobDescriptionIds = jobDescriptions.stream()
                .map(JobDescription::getId)
                .toList();
        Map<Long, JobDescriptionVersion> latestVersionMap = jobDescriptionVersionMapper
                .selectList(new LambdaQueryWrapper<JobDescriptionVersion>()
                        .in(JobDescriptionVersion::getJobDescriptionId, jobDescriptionIds)
                        .orderByDesc(JobDescriptionVersion::getVersion))
                .stream()
                .collect(Collectors.toMap(
                        JobDescriptionVersion::getJobDescriptionId,
                        Function.identity(),
                        // 同 JD 多版本时保留 version 最大的（排序后第一个进入 Map）
                        (existing, replacement) -> existing));
        return jobDescriptions.stream()
                .map(jd -> buildVO(jd, latestVersionMap.get(jd.getId())))
                .toList();
    }

    @Override
    public JobDescriptionAnalysisVO analyzeJobDescription(Long id) {
        // 1. 读数据（无事务）
        JobDescription jobDescription = findByIdOrThrow(id);
        JobDescriptionVersion version = findLatestVersion(jobDescription.getId());
        if (version == null) {
            throw new IllegalArgumentException("JD版本不存在");
        }
        // 2. CAS 获取解析权（短事务）：0/2/3 → 1，清空旧错误摘要。
        //    影响行数 0 表示已有其他请求在解析中，不得调用 AI，返回冲突。
        Integer claimed = transactionTemplate.execute(status ->
                jobDescriptionVersionMapper.claimForAnalysis(version.getId(), LocalDateTime.now()));
        if (claimed == null || claimed != 1) {
            throw new IllegalArgumentException("该版本正在解析中，请稍后重试");
        }
        // 3. AI 调用（事务外：长耗时 HTTP 调用不持有数据库事务）。
        //    唯一日志记录点：成功在全部校验通过后记录；失败按 attempted 语义记录并原样传播；
        //    成功日志之后的事务写入失败不回改 AI 调用日志。
        //    已获取解析权的任务任何终止性失败都必须结束为 3 + 固定安全摘要，
        //    不依赖 attempted（配置错误未进入调用尝试的任务同样要结束，不能卡在解析中）。
        LocalDateTime aiStartTime = LocalDateTime.now();
        AiResult<JdAnalysisResult> outcome;
        try {
            outcome = jdAnalysisAiService.analyze(version.getTitle(), version.getContent());
        } catch (AiServiceException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_JD_ANALYSIS, jobDescription.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_JD_VERSION, version.getId(), e, null, aiStartTime);
            endAsFailed(version.getId(), AiErrorType.safeSummaryOf(e.getErrorType()));
            throw e;
        } catch (RuntimeException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_JD_ANALYSIS, jobDescription.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_JD_VERSION, version.getId(),
                    AiErrorType.UNEXPECTED, e, null, aiStartTime);
            endAsFailed(version.getId(), AiErrorType.UNEXPECTED.safeSummary());
            throw e;
        }
        aiCallRecorder.recordSuccess(AiCallRecorder.SCENE_JD_ANALYSIS, jobDescription.getUserId(),
                AiCallRecorder.BUSINESS_TYPE_JD_VERSION, version.getId(), outcome.call(), aiStartTime);
        // 4. 写入（单事务：分析记录 + 版本状态 CAS 1→2 一起成功或一起回滚，不产生脏数据）。
        //    AI 已成功但业务持久化失败：保留 AI 成功日志，不新增 AI 失败日志；
        //    记录服务端业务错误，尝试把任务结束为 3（保存失败摘要），原异常继续传播。
        try {
            return transactionTemplate.execute(status ->
                    writeJdAnalysis(jobDescription, version, outcome));
        } catch (RuntimeException e) {
            log.error("JD解析结果持久化失败，versionId={}", version.getId(), e);
            endAsFailed(version.getId(), PERSIST_FAILED_SUMMARY);
            throw e;
        }
    }

    @Override
    public JobDescriptionAnalysisVO getJobDescriptionAnalysis(Long id) {
        findByIdOrThrow(id);
        JobDescriptionVersion version = findLatestVersion(id);
        if (version == null) {
            return null;
        }
        JobDescriptionAnalysis analysis = jobDescriptionAnalysisMapper.selectOne(
                new LambdaQueryWrapper<JobDescriptionAnalysis>()
                        .eq(JobDescriptionAnalysis::getJobDescriptionVersionId, version.getId())
                        .orderByDesc(JobDescriptionAnalysis::getId)
                        .last("LIMIT 1"));
        if (analysis == null) {
            return null;
        }
        return toAnalysisVO(analysis, parseAnalysisResult(analysis));
    }

    private JobDescription findByIdOrThrow(Long id) {
        // 归属校验：id + 当前用户，用户间数据隔离，他人 JD 视为不存在
        JobDescription jobDescription = jobDescriptionMapper.selectOne(
                new LambdaQueryWrapper<JobDescription>()
                        .eq(JobDescription::getId, id)
                        .eq(JobDescription::getUserId, currentUserProvider.getCurrentUserId())
                        .eq(JobDescription::getDeleted, 0));
        if (jobDescription == null) {
            throw new IllegalArgumentException("JD不存在");
        }
        return jobDescription;
    }

    private JobDescriptionAnalysisVO writeJdAnalysis(JobDescription jobDescription,
                                                     JobDescriptionVersion version,
                                                     AiResult<JdAnalysisResult> outcome) {
        JdAnalysisResult result = outcome.content();
        LocalDateTime now = LocalDateTime.now();
        JobDescriptionAnalysis analysis = new JobDescriptionAnalysis();
        analysis.setJobDescriptionVersionId(version.getId());
        // 1 分析成功；失败路径不会进入本方法，因此不会有"看起来成功"的脏数据
        analysis.setStatus(1);
        analysis.setAnalysisResult(serialize(result));
        analysis.setModelName(modelNameFrom(outcome.call()));
        analysis.setCreateTime(now);
        analysis.setUpdateTime(now);
        jobDescriptionAnalysisMapper.insert(analysis);

        // 版本状态 CAS：仅 1 → 2（解析权已在 AI 调用前获取）。
        // 影响行数不为 1 说明状态被并发改变（如人工重置），抛异常让本事务整体回滚，
        // 不留"新增分析结果但状态未更新"的半成品。
        int updated = jobDescriptionVersionMapper.markAnalysisSuccess(version.getId(), now);
        if (updated != 1) {
            throw new IllegalStateException("解析状态更新失败，versionId=" + version.getId());
        }

        return toAnalysisVO(analysis, result);
    }

    /**
     * 尝试把任务从 1 结束为 3 并写入固定安全摘要（CAS，独立短事务）。
     * 仅当当前状态仍为 1 时生效；未命中说明状态已被并发改变（如人工重置），仅告警不覆盖。
     * 更新本身失败只记录服务端错误，不吞掉原始业务异常（调用方继续向上抛出）。
     */
    private void endAsFailed(Long versionId, String safeSummary) {
        try {
            Integer updated = transactionTemplate.execute(status ->
                    jobDescriptionVersionMapper.markAnalysisFailed(versionId, safeSummary, LocalDateTime.now()));
            if (updated == null || updated != 1) {
                log.warn("解析失败状态更新 CAS 未命中，versionId={}", versionId);
            }
        } catch (RuntimeException e) {
            log.error("解析失败状态更新异常，versionId={}", versionId, e);
        }
    }

    private String serialize(JdAnalysisResult result) {
        try {
            // 统一由 JsonMapper 序列化，保证写入 json 列的内容始终是合法 JSON
            return jsonMapper.writeValueAsString(result);
        } catch (Exception e) {
            throw new IllegalStateException("分析结果序列化失败", e);
        }
    }

    private JdAnalysisResult parseAnalysisResult(JobDescriptionAnalysis analysis) {
        if (analysis.getAnalysisResult() == null || analysis.getAnalysisResult().isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(analysis.getAnalysisResult(), JdAnalysisResult.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("分析结果数据异常", e);
        }
    }

    /**
     * 展示用模型名：优先取 Provider 实际请求的模型名；缺失时回退到 Provider 标识，
     * 保证 model_name（NOT NULL）非空且不伪造真实模型名（Mock→mock、DeepSeek→请求模型、Ollama→配置模型）。
     */
    private String modelNameFrom(AiCallResult call) {
        String requestModel = call.getRequestModel();
        return requestModel == null || requestModel.isBlank() ? call.getProvider() : requestModel;
    }

    private JobDescriptionAnalysisVO toAnalysisVO(JobDescriptionAnalysis analysis,
                                                  JdAnalysisResult result) {
        JobDescriptionAnalysisVO vo = new JobDescriptionAnalysisVO();
        vo.setId(analysis.getId());
        vo.setJobDescriptionVersionId(analysis.getJobDescriptionVersionId());
        vo.setStatus(analysis.getStatus());
        vo.setAnalysisResult(result);
        vo.setModelName(analysis.getModelName());
        vo.setCreateTime(analysis.getCreateTime());
        return vo;
    }

    private JobDescriptionVersion findLatestVersion(Long jobDescriptionId) {
        return jobDescriptionVersionMapper.selectOne(
                new LambdaQueryWrapper<JobDescriptionVersion>()
                        .eq(JobDescriptionVersion::getJobDescriptionId, jobDescriptionId)
                        .orderByDesc(JobDescriptionVersion::getVersion)
                        .last("LIMIT 1"));
    }

    private JobDescriptionVO buildVO(JobDescription jobDescription, JobDescriptionVersion version) {
        JobDescriptionVO vo = new JobDescriptionVO();
        vo.setId(jobDescription.getId());
        vo.setUserId(jobDescription.getUserId());
        vo.setCreateTime(jobDescription.getCreateTime());
        vo.setUpdateTime(jobDescription.getUpdateTime());
        if (version != null) {
            vo.setLatestVersion(toVersionVO(version));
        }
        return vo;
    }

    private JobDescriptionVersionVO toVersionVO(JobDescriptionVersion version) {
        JobDescriptionVersionVO vo = new JobDescriptionVersionVO();
        vo.setId(version.getId());
        vo.setJobDescriptionId(version.getJobDescriptionId());
        vo.setVersion(version.getVersion());
        vo.setTitle(version.getTitle());
        vo.setContent(version.getContent());
        vo.setStatus(version.getStatus());
        vo.setErrorMessage(version.getErrorMessage());
        vo.setCreateTime(version.getCreateTime());
        vo.setUpdateTime(version.getUpdateTime());
        return vo;
    }

}
