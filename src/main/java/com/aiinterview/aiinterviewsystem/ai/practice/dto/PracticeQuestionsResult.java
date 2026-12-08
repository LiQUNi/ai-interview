package com.aiinterview.aiinterviewsystem.ai.practice.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * AI 练习生成结构化结果：恰好三类题型（CONCEPT/PRINCIPLE/SCENARIO）各一题。
 * 题型集合的完备性与唯一性由后端校验。
 */
@Data
public class PracticeQuestionsResult {

    @Valid
    @NotNull(message = "questions不能为空")
    @NotEmpty(message = "questions不能为空")
    @Size(min = 3, max = 3, message = "questions必须恰好3题（概念/原理/场景各一题）")
    private List<PracticeQuestionItem> questions;

    @Data
    public static class PracticeQuestionItem {

        @NotBlank(message = "questionType不能为空")
        @Pattern(regexp = "CONCEPT|PRINCIPLE|SCENARIO", message = "questionType必须是CONCEPT/PRINCIPLE/SCENARIO")
        private String questionType;

        @NotBlank(message = "title不能为空")
        @Size(max = 200, message = "title长度不能超过200个字符")
        private String title;

        @NotBlank(message = "questionContent不能为空")
        private String questionContent;

        @Size(max = 500, message = "trainingGoal长度不能超过500个字符")
        private String trainingGoal;

        private List<String> referenceAnswerPoints;

    }

}
