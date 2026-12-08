package com.aiinterview.aiinterviewsystem.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 练习题 VO。
 */
@Data
public class PracticeQuestionVO {

    private Long id;

    private Long weakPointId;

    private Long userId;

    /**
     * CONCEPT / PRINCIPLE / SCENARIO
     */
    private String questionType;

    private String title;

    private String questionContent;

    private String trainingGoal;

    private List<String> referenceAnswerPoints;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
