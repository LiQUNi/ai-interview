package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.service.PracticeService;
import com.aiinterview.aiinterviewsystem.vo.PracticeQuestionVO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 练习接口：
 * - POST /weak-points/{id}/practice-questions  生成三类练习题（幂等，整组写入）
 * - GET  /weak-points/{id}/practice-questions  查询练习题
 */
@RestController
@RequestMapping("/weak-points")
public class PracticeController {

    private final PracticeService practiceService;

    public PracticeController(PracticeService practiceService) {
        this.practiceService = practiceService;
    }

    @PostMapping("/{id}/practice-questions")
    public Result<List<PracticeQuestionVO>> generatePracticeQuestions(@PathVariable Long id) {
        return Result.success(practiceService.generatePracticeQuestions(id));
    }

    @GetMapping("/{id}/practice-questions")
    public Result<List<PracticeQuestionVO>> getPracticeQuestions(@PathVariable Long id) {
        return Result.success(practiceService.getPracticeQuestions(id));
    }

}
