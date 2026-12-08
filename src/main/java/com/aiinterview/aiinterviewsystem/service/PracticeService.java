package com.aiinterview.aiinterviewsystem.service;

import com.aiinterview.aiinterviewsystem.vo.PracticeQuestionVO;

import java.util.List;

public interface PracticeService {

    /**
     * 为薄弱点生成三类练习题（概念/原理/场景，整组写入，幂等）：
     * 已生成时直接返回已有题目，不重复调用 AI。
     */
    List<PracticeQuestionVO> generatePracticeQuestions(Long weakPointId);

    /**
     * 查询薄弱点已有的练习题。
     */
    List<PracticeQuestionVO> getPracticeQuestions(Long weakPointId);

}
