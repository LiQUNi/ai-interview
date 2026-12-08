package com.aiinterview.aiinterviewsystem.ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * JD AI 解析结构化结果。
 * 业务层只依赖该对象，不依赖自然语言字符串。
 */
@Data
public class JdAnalysisResult {

    @NotBlank(message = "position不能为空")
    private String position;

    /**
     * 岗位级别（如 初级/中级/高级），模型无法可靠判断时可为 null
     */
    private String positionLevel;

    @NotNull(message = "skills不能为空")
    @NotEmpty(message = "skills不能为空")
    @Valid
    private List<JdSkillItem> skills;

    /**
     * 岗位要求列表，可为空列表
     */
    private List<String> requirements;

    /**
     * 可用于后续面试的测试方向，可为空列表
     */
    private List<String> testDirections;

    @Data
    public static class JdSkillItem {

        @NotBlank(message = "skill.name不能为空")
        private String name;

        @NotBlank(message = "skill.importance不能为空")
        private String importance;

    }

}
