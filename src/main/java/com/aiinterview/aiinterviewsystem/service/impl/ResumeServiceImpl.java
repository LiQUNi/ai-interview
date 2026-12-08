package com.aiinterview.aiinterviewsystem.service.impl;

import com.aiinterview.aiinterviewsystem.ai.AiCallRecorder;
import com.aiinterview.aiinterviewsystem.ai.AiResult;
import com.aiinterview.aiinterviewsystem.ai.dto.ResumeAnalysisResult;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.resume.ResumeAnalysisAiService;
import com.aiinterview.aiinterviewsystem.dto.CreateResumeDTO;
import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.security.CurrentUserProvider;
import com.aiinterview.aiinterviewsystem.service.ResumeService;
import com.aiinterview.aiinterviewsystem.service.resume.ResumeFileParsingService;
import com.aiinterview.aiinterviewsystem.vo.ResumeAnalysisVO;
import com.aiinterview.aiinterviewsystem.vo.ResumeDetailVO;
import com.aiinterview.aiinterviewsystem.vo.ResumeVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

@Slf4j
@Service
public class ResumeServiceImpl implements ResumeService {

    /** AI 已成功、但分析结果持久化失败时写入业务表的固定摘要 */
    private static final String PERSIST_FAILED_SUMMARY = "解析结果保存失败，请稍后重试";

    private final ResumeMapper resumeMapper;

    private final ResumeAnalysisMapper resumeAnalysisMapper;

    private final ResumeAnalysisAiService resumeAnalysisAiService;

    private final ResumeFileParsingService resumeFileParsingService;

    private final AiCallRecorder aiCallRecorder;

    private final CurrentUserProvider currentUserProvider;

    private final JsonMapper jsonMapper;

    private final TransactionTemplate transactionTemplate;

    public ResumeServiceImpl(ResumeMapper resumeMapper,
                             ResumeAnalysisMapper resumeAnalysisMapper,
                             ResumeAnalysisAiService resumeAnalysisAiService,
                             ResumeFileParsingService resumeFileParsingService,
                             AiCallRecorder aiCallRecorder,
                             CurrentUserProvider currentUserProvider,
                             JsonMapper jsonMapper,
                             TransactionTemplate transactionTemplate) {
        this.resumeMapper = resumeMapper;
        this.resumeAnalysisMapper = resumeAnalysisMapper;
        this.resumeAnalysisAiService = resumeAnalysisAiService;
        this.resumeFileParsingService = resumeFileParsingService;
        this.aiCallRecorder = aiCallRecorder;
        this.currentUserProvider = currentUserProvider;
        this.jsonMapper = jsonMapper;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public ResumeDetailVO createResume(CreateResumeDTO createResumeDTO) {
        return createResume(createResumeDTO.getContent());
    }

    @Override
    public ResumeDetailVO createResumeFromFile(MultipartFile file) {
        // 文件 → 文本：解析失败抛 IllegalArgumentException（不创建任何记录），不触发 AI 分析
        String content = resumeFileParsingService.extractText(file);
        return createResume(content);
    }

    /** 两条创建路径（文本 / 文件）共用的保存逻辑：归属用户由认证上下文决定，客户端无法指定 */
    private ResumeDetailVO createResume(String content) {
        LocalDateTime now = LocalDateTime.now();
        Resume resume = new Resume();
        // 归属用户由认证上下文决定，客户端无法指定
        resume.setUserId(currentUserProvider.getCurrentUserId());
        resume.setContent(content);
        // deleted 不设置，插入时省略该列，由数据库默认值 0 填充
        // 新建简历必然是待解析状态，显式设置 0，与数据库默认值保持一致
        resume.setStatus(0);
        resume.setCreateTime(now);
        resume.setUpdateTime(now);
        resumeMapper.insert(resume);

        ResumeDetailVO vo = new ResumeDetailVO();
        vo.setId(resume.getId());
        vo.setUserId(resume.getUserId());
        vo.setContent(resume.getContent());
        vo.setStatus(resume.getStatus());
        vo.setCreateTime(resume.getCreateTime());
        vo.setUpdateTime(resume.getUpdateTime());
        return vo;
    }

    @Override
    public ResumeDetailVO getResume(Long id) {
        Resume resume = findByIdOrThrow(id);
        ResumeDetailVO vo = new ResumeDetailVO();
        vo.setId(resume.getId());
        vo.setUserId(resume.getUserId());
        vo.setContent(resume.getContent());
        vo.setStatus(resume.getStatus());
        vo.setErrorMessage(resume.getErrorMessage());
        vo.setCreateTime(resume.getCreateTime());
        vo.setUpdateTime(resume.getUpdateTime());
        vo.setLatestAnalysis(getResumeAnalysis(id));
        return vo;
    }

    @Override
    public List<ResumeVO> listResumes() {
        Long userId = currentUserProvider.getCurrentUserId();
        List<Resume> resumes = resumeMapper.selectList(
                new LambdaQueryWrapper<Resume>()
                        .eq(Resume::getUserId, userId)
                        .eq(Resume::getDeleted, 0)
                        .orderByDesc(Resume::getId));
        if (resumes.isEmpty()) {
            return Collections.emptyList();
        }
        return resumes.stream()
                .map(resume -> {
                    ResumeVO vo = new ResumeVO();
                    vo.setId(resume.getId());
                    vo.setUserId(resume.getUserId());
                    vo.setStatus(resume.getStatus());
                    vo.setErrorMessage(resume.getErrorMessage());
                    vo.setCreateTime(resume.getCreateTime());
                    vo.setUpdateTime(resume.getUpdateTime());
                    return vo;
                })
                .toList();
    }

    @Override
    public ResumeAnalysisVO analyzeResume(Long id) {
        // 1. 读数据（无事务）
        Resume resume = findByIdOrThrow(id);
        // 2. CAS 获取解析权（短事务）：0/2/3 → 1，清空旧错误摘要。
        //    影响行数 0 表示已有其他请求在解析中，不得调用 AI，返回冲突。
        Integer claimed = transactionTemplate.execute(status ->
                resumeMapper.claimForAnalysis(resume.getId(), LocalDateTime.now()));
        if (claimed == null || claimed != 1) {
            throw new IllegalArgumentException("该简历正在解析中，请稍后重试");
        }
        // 3. AI 调用（事务外：长耗时 HTTP 调用不持有数据库事务）。
        //    唯一日志记录点：成功在全部校验通过后记录；失败按 attempted 语义记录并原样传播；
        //    成功日志之后的事务写入失败不回改 AI 调用日志。
        //    已获取解析权的任务任何终止性失败都必须结束为 3 + 固定安全摘要，
        //    不依赖 attempted（配置错误未进入调用尝试的任务同样要结束，不能卡在解析中）。
        LocalDateTime aiStartTime = LocalDateTime.now();
        AiResult<ResumeAnalysisResult> outcome;
        try {
            outcome = resumeAnalysisAiService.analyze(resume.getContent());
        } catch (AiServiceException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_RESUME_ANALYSIS, resume.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_RESUME, resume.getId(), e, null, aiStartTime);
            endAsFailed(resume.getId(), AiErrorType.safeSummaryOf(e.getErrorType()));
            throw e;
        } catch (RuntimeException e) {
            aiCallRecorder.recordFailure(AiCallRecorder.SCENE_RESUME_ANALYSIS, resume.getUserId(),
                    AiCallRecorder.BUSINESS_TYPE_RESUME, resume.getId(),
                    AiErrorType.UNEXPECTED, e, null, aiStartTime);
            endAsFailed(resume.getId(), AiErrorType.UNEXPECTED.safeSummary());
            throw e;
        }
        aiCallRecorder.recordSuccess(AiCallRecorder.SCENE_RESUME_ANALYSIS, resume.getUserId(),
                AiCallRecorder.BUSINESS_TYPE_RESUME, resume.getId(), outcome.call(), aiStartTime);
        // 4. 写入（单事务：分析记录 + 简历状态 CAS 1→2 一起成功或一起回滚，不产生脏数据）。
        //    AI 已成功但业务持久化失败：保留 AI 成功日志，不新增 AI 失败日志；
        //    记录服务端业务错误，尝试把任务结束为 3（保存失败摘要），原异常继续传播。
        try {
            return transactionTemplate.execute(status -> writeResumeAnalysis(resume, outcome));
        } catch (RuntimeException e) {
            log.error("简历解析结果持久化失败，resumeId={}", resume.getId(), e);
            endAsFailed(resume.getId(), PERSIST_FAILED_SUMMARY);
            throw e;
        }
    }

    @Override
    public ResumeAnalysisVO getResumeAnalysis(Long id) {
        findByIdOrThrow(id);
        ResumeAnalysis analysis = resumeAnalysisMapper.selectOne(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getResumeId, id)
                        .orderByDesc(ResumeAnalysis::getId)
                        .last("LIMIT 1"));
        if (analysis == null) {
            return null;
        }
        return toAnalysisVO(analysis, parseAnalysisResult(analysis));
    }

    private Resume findByIdOrThrow(Long id) {
        // 归属校验：id + 当前用户，用户间数据隔离，他人简历视为不存在
        Resume resume = resumeMapper.selectOne(
                new LambdaQueryWrapper<Resume>()
                        .eq(Resume::getId, id)
                        .eq(Resume::getUserId, currentUserProvider.getCurrentUserId())
                        .eq(Resume::getDeleted, 0));
        if (resume == null) {
            throw new IllegalArgumentException("简历不存在");
        }
        return resume;
    }

    private ResumeAnalysisVO writeResumeAnalysis(Resume resume, AiResult<ResumeAnalysisResult> outcome) {
        ResumeAnalysisResult result = outcome.content();
        LocalDateTime now = LocalDateTime.now();
        ResumeAnalysis analysis = new ResumeAnalysis();
        analysis.setResumeId(resume.getId());
        // 1 分析成功；失败路径不会进入本方法，因此不会有"看起来成功"的脏数据
        analysis.setStatus(1);
        analysis.setAnalysisResult(serialize(result));
        analysis.setModelName(modelNameFrom(outcome.call()));
        analysis.setCreateTime(now);
        analysis.setUpdateTime(now);
        resumeAnalysisMapper.insert(analysis);

        // 简历状态 CAS：仅 1 → 2（解析权已在 AI 调用前获取）。
        // 影响行数不为 1 说明状态被并发改变（如人工重置），抛异常让本事务整体回滚，
        // 不留"新增分析结果但状态未更新"的半成品。
        int updated = resumeMapper.markAnalysisSuccess(resume.getId(), now);
        if (updated != 1) {
            throw new IllegalStateException("解析状态更新失败，resumeId=" + resume.getId());
        }

        return toAnalysisVO(analysis, result);
    }

    /**
     * 尝试把任务从 1 结束为 3 并写入固定安全摘要（CAS，独立短事务）。
     * 仅当当前状态仍为 1 时生效；未命中说明状态已被并发改变（如人工重置），仅告警不覆盖。
     * 更新本身失败只记录服务端错误，不吞掉原始业务异常（调用方继续向上抛出）。
     */
    private void endAsFailed(Long resumeId, String safeSummary) {
        try {
            Integer updated = transactionTemplate.execute(status ->
                    resumeMapper.markAnalysisFailed(resumeId, safeSummary, LocalDateTime.now()));
            if (updated == null || updated != 1) {
                log.warn("解析失败状态更新 CAS 未命中，resumeId={}", resumeId);
            }
        } catch (RuntimeException e) {
            log.error("解析失败状态更新异常，resumeId={}", resumeId, e);
        }
    }

    private String serialize(ResumeAnalysisResult result) {
        try {
            // 统一由 JsonMapper 序列化，保证写入 json 列的内容始终是合法 JSON
            return jsonMapper.writeValueAsString(result);
        } catch (Exception e) {
            throw new IllegalStateException("分析结果序列化失败", e);
        }
    }

    private ResumeAnalysisResult parseAnalysisResult(ResumeAnalysis analysis) {
        if (analysis.getAnalysisResult() == null || analysis.getAnalysisResult().isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(analysis.getAnalysisResult(), ResumeAnalysisResult.class);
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

    private ResumeAnalysisVO toAnalysisVO(ResumeAnalysis analysis, ResumeAnalysisResult result) {
        ResumeAnalysisVO vo = new ResumeAnalysisVO();
        vo.setId(analysis.getId());
        vo.setResumeId(analysis.getResumeId());
        vo.setStatus(analysis.getStatus());
        vo.setAnalysisResult(result);
        vo.setModelName(analysis.getModelName());
        vo.setCreateTime(analysis.getCreateTime());
        return vo;
    }

}
