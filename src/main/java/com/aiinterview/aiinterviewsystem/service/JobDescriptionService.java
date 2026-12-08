package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.dto.CreateJobDescriptionDTO;
import com.aiinterview.aiinterviewsystem.vo.JobDescriptionAnalysisVO;
import com.aiinterview.aiinterviewsystem.vo.JobDescriptionVO;

import java.util.List;

public interface JobDescriptionService {

    JobDescriptionVO createJobDescription(CreateJobDescriptionDTO createJobDescriptionDTO);

    JobDescriptionVO getJobDescription(Long id);

    /**
     * 查询当前登录用户的 JD 列表（归属用户由认证上下文决定，不再由调用方传入）。
     */
    List<JobDescriptionVO> listJobDescriptions();

    /**
     * 触发 JD 最新版本的 AI 解析并保存分析结果。
     * AI 调用失败时不会写入任何分析数据。
     */
    JobDescriptionAnalysisVO analyzeJobDescription(Long id);

    /**
     * 查询 JD 最新一次分析结果；从未分析过时返回 null。
     */
    JobDescriptionAnalysisVO getJobDescriptionAnalysis(Long id);

}
