package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.dto.CreateJobDescriptionDTO;
import com.aiinterview.aiinterviewsystem.dto.CreateResumeDTO;
import com.aiinterview.aiinterviewsystem.dto.SubmitAnswerDTO;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 输入长度上限的纯校验层测试（不启动 Spring 上下文）。
 *
 * <p>Bean Validation 的 {@code @Size} 按 Java {@code String.length()} 计数，即
 * <b>UTF-16 code unit</b>（一个 emoji/代理对计为 2），不是 Unicode code point，也不是 UTF-8 字节数。
 * 本类锁定回答 2000、简历 16000、JD 16000 三个边界与该计数口径。
 */
class InputLengthValidationTests {

    private static final Validator VALIDATOR =
            Validation.buildDefaultValidatorFactory().getValidator();

    private static boolean valid(Object dto) {
        Set<ConstraintViolation<Object>> violations = VALIDATOR.validate(dto);
        return violations.isEmpty();
    }

    private static SubmitAnswerDTO answer(String content) {
        SubmitAnswerDTO dto = new SubmitAnswerDTO();
        dto.setContent(content);
        return dto;
    }

    private static CreateResumeDTO resume(String content) {
        CreateResumeDTO dto = new CreateResumeDTO();
        dto.setContent(content);
        return dto;
    }

    private static CreateJobDescriptionDTO jd(String content) {
        CreateJobDescriptionDTO dto = new CreateJobDescriptionDTO();
        dto.setTitle("JD标题");
        dto.setContent(content);
        return dto;
    }

    @Test
    void answer_allows1999And2000_rejects2001() {
        assertTrue(valid(answer("a".repeat(1999))));
        assertTrue(valid(answer("a".repeat(2000))));
        assertFalse(valid(answer("a".repeat(2001))));
    }

    @Test
    void resume_allows15999And16000_rejects16001() {
        assertTrue(valid(resume("a".repeat(15999))));
        assertTrue(valid(resume("a".repeat(16000))));
        assertFalse(valid(resume("a".repeat(16001))));
    }

    @Test
    void jd_allows15999And16000_rejects16001() {
        assertTrue(valid(jd("a".repeat(15999))));
        assertTrue(valid(jd("a".repeat(16000))));
        assertFalse(valid(jd("a".repeat(16001))));
    }

    @Test
    void sizeCountsUtf16CodeUnits_notCodePoints() {
        String oneEmoji = "😀";
        assertEquals(2, oneEmoji.length(), "单个 emoji 在 UTF-16 下占 2 个 code unit");
        assertEquals(1, oneEmoji.codePointCount(0, oneEmoji.length()), "单个 emoji 是 1 个 code point");
        // 1000 个 emoji = 2000 UTF-16 code unit → 恰好通过；1001 个 = 2002 → 拒绝
        assertTrue(valid(answer(oneEmoji.repeat(1000))));
        assertFalse(valid(answer(oneEmoji.repeat(1001))));
    }

    @Test
    void notBlankStillApplies() {
        assertFalse(valid(answer("")), "空串仍由 @NotBlank 拦截");
        assertFalse(valid(answer("   ")), "纯空白仍由 @NotBlank 拦截");
        assertFalse(valid(resume(null)), "null 仍由 @NotBlank 拦截");
    }
}
