package com.aiinterview.aiinterviewsystem.controller;

import com.aiinterview.aiinterviewsystem.common.Result;
import com.aiinterview.aiinterviewsystem.dto.CreateInterviewSessionDTO;
import com.aiinterview.aiinterviewsystem.dto.SubmitAnswerDTO;
import com.aiinterview.aiinterviewsystem.service.InterviewSessionService;
import com.aiinterview.aiinterviewsystem.vo.InterviewMessageVO;
import com.aiinterview.aiinterviewsystem.vo.InterviewSessionVO;
import com.aiinterview.aiinterviewsystem.vo.SubmitAnswerResultVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/interview-sessions")
public class InterviewSessionController {

    private final InterviewSessionService interviewSessionService;

    public InterviewSessionController(InterviewSessionService interviewSessionService) {
        this.interviewSessionService = interviewSessionService;
    }

    @PostMapping
    public Result<InterviewSessionVO> createSession(@Valid @RequestBody CreateInterviewSessionDTO createInterviewSessionDTO) {
        return Result.success(interviewSessionService.createSession(createInterviewSessionDTO));
    }

    @GetMapping
    public Result<List<InterviewSessionVO>> listSessions() {
        // 列表只返回当前登录用户的数据，归属由认证上下文决定
        return Result.success(interviewSessionService.listSessions());
    }

    @GetMapping("/{id}")
    public Result<InterviewSessionVO> getSession(@PathVariable Long id) {
        return Result.success(interviewSessionService.getSession(id));
    }

    @PostMapping("/{id}/start")
    public Result<InterviewMessageVO> start(@PathVariable Long id) {
        return Result.success(interviewSessionService.start(id));
    }

    @PostMapping("/{id}/answers")
    public Result<SubmitAnswerResultVO> submitAnswer(@PathVariable Long id,
                                                     @Valid @RequestBody SubmitAnswerDTO submitAnswerDTO) {
        return Result.success(interviewSessionService.submitAnswer(id, submitAnswerDTO.getContent()));
    }

    @PostMapping("/{id}/next-question")
    public Result<InterviewMessageVO> nextQuestion(@PathVariable Long id) {
        return Result.success(interviewSessionService.nextQuestion(id));
    }

    @PostMapping("/{id}/end")
    public Result<InterviewSessionVO> end(@PathVariable Long id) {
        return Result.success(interviewSessionService.end(id));
    }

    @GetMapping("/{id}/messages")
    public Result<List<InterviewMessageVO>> getMessages(@PathVariable Long id) {
        return Result.success(interviewSessionService.getMessages(id));
    }

}
