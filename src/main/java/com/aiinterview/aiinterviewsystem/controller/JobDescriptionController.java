package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.dto.CreateJobDescriptionDTO;
import com.aiinterview.aiinterviewsystem.service.JobDescriptionService;
import com.aiinterview.aiinterviewsystem.vo.JobDescriptionAnalysisVO;
import com.aiinterview.aiinterviewsystem.vo.JobDescriptionVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/job-descriptions")
public class JobDescriptionController {

    private final JobDescriptionService jobDescriptionService;

    public JobDescriptionController(JobDescriptionService jobDescriptionService) {
        this.jobDescriptionService = jobDescriptionService;
    }

    @PostMapping
    public Result<JobDescriptionVO> createJobDescription(@Valid @RequestBody CreateJobDescriptionDTO createJobDescriptionDTO) {
        return Result.success(jobDescriptionService.createJobDescription(createJobDescriptionDTO));
    }

    @GetMapping("/{id}")
    public Result<JobDescriptionVO> getJobDescription(@PathVariable Long id) {
        return Result.success(jobDescriptionService.getJobDescription(id));
    }

    @GetMapping
    public Result<List<JobDescriptionVO>> listJobDescriptions() {
        // 列表只返回当前登录用户的数据，归属由认证上下文决定
        return Result.success(jobDescriptionService.listJobDescriptions());
    }

    @PostMapping("/{id}/analyze")
    public Result<JobDescriptionAnalysisVO> analyzeJobDescription(@PathVariable Long id) {
        return Result.success(jobDescriptionService.analyzeJobDescription(id));
    }

    @GetMapping("/{id}/analysis")
    public Result<JobDescriptionAnalysisVO> getJobDescriptionAnalysis(@PathVariable Long id) {
        // 从未分析过时 data 为 null，由前端判断展示"未分析"状态
        return Result.success(jobDescriptionService.getJobDescriptionAnalysis(id));
    }

}
