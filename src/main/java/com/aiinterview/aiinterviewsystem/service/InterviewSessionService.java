package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.dto.CreateInterviewSessionDTO;
import com.aiinterview.aiinterviewsystem.vo.InterviewMessageVO;
import com.aiinterview.aiinterviewsystem.vo.InterviewSessionVO;
import com.aiinterview.aiinterviewsystem.vo.SubmitAnswerResultVO;

import java.util.List;

public interface InterviewSessionService {

    /**
     * 创建面试会话（绑定 JD 版本与简历，状态 INIT）。
     */
    InterviewSessionVO createSession(CreateInterviewSessionDTO createInterviewSessionDTO);

    /**
     * 开始面试：INIT → WAIT_ANSWER，AI 生成第一题并保存问题消息。
     */
    InterviewMessageVO start(Long sessionId);

    /**
     * 提交回答：WAIT_ANSWER → FOLLOW_UP / SWITCH / END，
     * 保存回答与结构化分析消息。AI 分析失败时不产生任何状态变化。
     */
    SubmitAnswerResultVO submitAnswer(Long sessionId, String content);

    /**
     * 生成下一题：FOLLOW_UP / SWITCH → WAIT_ANSWER。
     */
    InterviewMessageVO nextQuestion(Long sessionId);

    /**
     * 手动结束面试：非 END 状态 → END。
     */
    InterviewSessionVO end(Long sessionId);

    /**
     * 查询会话状态。
     */
    InterviewSessionVO getSession(Long sessionId);

    /**
     * 查询当前登录用户的全部面试会话（id 倒序，含 JD 标题与回答轮数，供列表页使用）。
     */
    List<InterviewSessionVO> listSessions();

    /**
     * 查询会话全部消息（按时间顺序）。
     */
    List<InterviewMessageVO> getMessages(Long sessionId);
}
