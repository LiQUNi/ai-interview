package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.dto.CreateResumeDTO;
import com.aiinterview.aiinterviewsystem.service.ResumeService;
import com.aiinterview.aiinterviewsystem.vo.ResumeAnalysisVO;
import com.aiinterview.aiinterviewsystem.vo.ResumeDetailVO;
import com.aiinterview.aiinterviewsystem.vo.ResumeVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/resumes")
public class ResumeController {

    private final ResumeService resumeService;

    public ResumeController(ResumeService resumeService) {
        this.resumeService = resumeService;
    }

    @PostMapping
    public Result<ResumeDetailVO> createResume(@Valid @RequestBody CreateResumeDTO createResumeDTO) {
        return Result.success(resumeService.createResume(createResumeDTO));
    }

    @PostMapping("/upload")
    public Result<ResumeDetailVO> uploadResume(@RequestParam("file") MultipartFile file) {
        // 文件解析与保存均在 Service 完成；上传只保存简历，不触发 AI 分析
        return Result.success(resumeService.createResumeFromFile(file));
    }

    @GetMapping("/{id}")
    public Result<ResumeDetailVO> getResume(@PathVariable Long id) {
        return Result.success(resumeService.getResume(id));
    }

    @GetMapping
    public Result<List<ResumeVO>> listResumes() {
        // 列表只返回当前登录用户的数据，归属由认证上下文决定
        return Result.success(resumeService.listResumes());
    }

    @PostMapping("/{id}/analyze")
    public Result<ResumeAnalysisVO> analyzeResume(@PathVariable Long id) {
        return Result.success(resumeService.analyzeResume(id));
    }

    @GetMapping("/{id}/analysis")
    public Result<ResumeAnalysisVO> getResumeAnalysis(@PathVariable Long id) {
        // 从未分析过时 data 为 null，由前端判断展示"未分析"状态
        return Result.success(resumeService.getResumeAnalysis(id));
    }

}
