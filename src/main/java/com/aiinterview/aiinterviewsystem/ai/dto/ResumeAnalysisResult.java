package com.aiinterview.aiinterviewsystem.ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 简历 AI 解析结构化结果。
 * 业务层只依赖该对象，不依赖自然语言字符串。
 */
@Data
public class ResumeAnalysisResult {

    /**
     * 候选人概述
     */
    @NotBlank(message = "summary不能为空")
    private String summary;

    /**
     * 技术栈列表
     */
    @NotNull(message = "skills不能为空")
    private List<String> skills;

    /**
     * 工作/实践经历，可为空列表
     */
    @Valid
    private List<ExperienceItem> experiences;

    /**
     * 项目经历，可为空列表
     */
    @Valid
    private List<ProjectItem> projects;

    /**
     * 可验证的技术经验证据，可为空列表
     */
    @Valid
    private List<EvidenceItem> evidence;

    @Data
    public static class ExperienceItem {

        @NotBlank(message = "experience.company不能为空")
        private String company;

        private String position;

        private String duration;

        private String description;

    }

    @Data
    public static class ProjectItem {

        @NotBlank(message = "project.name不能为空")
        private String name;

        private String description;

        private List<String> responsibilities;

        private List<String> techStack;

        /**
         * 项目难点 / 亮点
         */
        private List<String> highlights;

    }

    @Data
    public static class EvidenceItem {

        @NotBlank(message = "evidence.skill不能为空")
        private String skill;

        private String detail;

    }

}
