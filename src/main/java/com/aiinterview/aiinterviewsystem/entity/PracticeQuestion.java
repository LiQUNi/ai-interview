package com.aiinterview.aiinterviewsystem.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 练习题实体：每个薄弱点每类题型最多一条（(weak_point_id, question_type) 唯一）。
 */
@Data
@TableName("practice_question")
public class PracticeQuestion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long weakPointId;

    /**
     * 冗余自薄弱点
     */
    private Long userId;

    /**
     * 题型：CONCEPT / PRINCIPLE / SCENARIO
     */
    private String questionType;

    private String title;

    private String questionContent;

    private String trainingGoal;

    /**
     * 参考答案要点数组（JSON）
     */
    private String referenceAnswerPoints;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
