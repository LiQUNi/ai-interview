package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.dto.CreateResumeDTO;
import com.aiinterview.aiinterviewsystem.vo.ResumeAnalysisVO;
import com.aiinterview.aiinterviewsystem.vo.ResumeDetailVO;
import com.aiinterview.aiinterviewsystem.vo.ResumeVO;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface ResumeService {

    ResumeDetailVO createResume(CreateResumeDTO createResumeDTO);

    /**
     * 从上传的简历文件（PDF / DOCX）解析文本并创建简历，响应与文本创建一致。
     * 解析失败抛 IllegalArgumentException，不会创建任何简历记录；
     * 创建后不自动触发 AI 分析，分析仍由 {@link #analyzeResume} 触发。
     */
    ResumeDetailVO createResumeFromFile(MultipartFile file);

    ResumeDetailVO getResume(Long id);

    /**
     * 查询当前登录用户的简历列表（归属用户由认证上下文决定，不再由调用方传入）。
     */
    List<ResumeVO> listResumes();

    /**
     * 触发简历 AI 解析并保存分析结果。
     * AI 调用失败时不会写入任何分析数据。
     */
    ResumeAnalysisVO analyzeResume(Long id);

    /**
     * 查询简历最新一次分析结果；从未分析过时返回 null。
     */
    ResumeAnalysisVO getResumeAnalysis(Long id);

}
