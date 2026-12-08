package com.aiinterview.aiinterviewsystem.service.resume;

import com.aiinterview.aiinterviewsystem.support.ResumeFileFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ResumeFileParsingService 纯单元测试（无 Spring 上下文、无数据库、无真实 AI、无外部服务）：
 * 测试样本由 {@link ResumeFileFixtures} 实时生成字节流，不依赖用户本地文件与外部网络，
 * 可重复执行。覆盖：
 * - 合法 PDF / DOCX 正确提取文本且不被截断
 * - 空文件 / 不支持的 TXT / 伪造扩展名 / 损坏文件 / 无文本层 PDF / 超长文档 均被拒绝并给出对应中文提示
 * - 类型判断基于文件实际内容（PDF 字节命名为 .txt 仍可正常解析）
 */
class ResumeFileParsingServiceTests {

    private final ResumeFileParsingService service = new ResumeFileParsingService();

    @Test
    void extractText_validPdf_returnsCompleteText() throws IOException {
        byte[] pdf = ResumeFileFixtures.createPdf(
                "Name: Alice Zhang",
                "Position: Java Backend Engineer",
                "Skills: Java, Spring Boot, MySQL");

        String text = service.extractText(
                new MockMultipartFile("file", "resume.pdf", "application/pdf", pdf));

        // 内容完整提取；末行存在即证明未被意外截断
        assertTrue(text.contains("Name: Alice Zhang"));
        assertTrue(text.contains("Position: Java Backend Engineer"));
        assertTrue(text.contains("Skills: Java, Spring Boot, MySQL"));
    }

    @Test
    void extractText_validDocx_returnsCompleteText() throws IOException {
        byte[] docx = ResumeFileFixtures.createDocx("姓名：李四", "岗位：后端开发工程师", "技能：Java、Spring Boot、MySQL");

        String text = service.extractText(
                new MockMultipartFile("file", "resume.docx", "application/octet-stream", docx));

        assertTrue(text.contains("姓名：李四"));
        assertTrue(text.contains("岗位：后端开发工程师"));
        assertTrue(text.contains("技能：Java、Spring Boot、MySQL"));
    }

    @Test
    void extractText_emptyFile_rejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.extractText(
                new MockMultipartFile("file", "resume.pdf", "application/pdf", new byte[0])));
        assertTrue(e.getMessage().contains("文件为空"));
    }

    @Test
    void extractText_nullFile_rejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.extractText(null));
        assertTrue(e.getMessage().contains("文件为空"));
    }

    @Test
    void extractText_unsupportedTxt_rejected() {
        MockMultipartFile file = new MockMultipartFile("file", "resume.txt", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.extractText(file));
        assertTrue(e.getMessage().contains("仅支持 PDF 和 Word(.docx)"));
    }

    @Test
    void extractText_fakePdfExtension_rejected() {
        // 纯文本内容伪装成 .pdf：按文件实际内容检测为 text/plain，拒绝
        MockMultipartFile file = new MockMultipartFile("file", "resume.pdf", "application/pdf",
                "not a real pdf content".getBytes(StandardCharsets.UTF_8));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.extractText(file));
        assertTrue(e.getMessage().contains("仅支持 PDF 和 Word(.docx)"));
    }

    @Test
    void extractText_corruptPdf_rejected() {
        // 带 PDF 魔数但内容非法的字节：通过类型检测，解析阶段失败
        byte[] corrupt = "%PDF-1.4\nnot a real pdf content\n".repeat(4).getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "resume.pdf", "application/pdf", corrupt);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.extractText(file));
        assertTrue(e.getMessage().contains("无法解析"));
    }

    @Test
    void extractText_pdfWithoutTextLayer_rejected() throws IOException {
        // 空白页 PDF（无任何文本层，如扫描件）：解析成功但提取为空，明确拒绝（不做 OCR）
        byte[] blank = ResumeFileFixtures.createPdf();
        MockMultipartFile file = new MockMultipartFile("file", "scan.pdf", "application/pdf", blank);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.extractText(file));
        assertTrue(e.getMessage().contains("未能从文件中提取到文本内容"));
    }

    @Test
    void extractText_overMaxTextLength_rejected() throws IOException {
        // 6 段 × 3500 字符 = 21000 字符 > 16000 上限：明确报错，不允许静默截断
        byte[] longDocx = ResumeFileFixtures.createDocx("a".repeat(3500), "b".repeat(3500), "c".repeat(3500),
                "d".repeat(3500), "e".repeat(3500), "f".repeat(3500));
        MockMultipartFile file = new MockMultipartFile("file", "long.docx", "application/octet-stream", longDocx);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.extractText(file));
        assertTrue(e.getMessage().contains("简历内容过长"));
    }

    @Test
    void extractText_nearMaxTextLength_accepted() throws IOException {
        // 3 段 × 5000 = 15000 字符（含段落分隔符仍低于 16000）：应正常提取，不误杀
        byte[] nearLimitDocx = ResumeFileFixtures.createDocx(
                "a".repeat(5000), "b".repeat(5000), "c".repeat(5000));
        MockMultipartFile file = new MockMultipartFile("file", "near.docx", "application/octet-stream", nearLimitDocx);

        String text = service.extractText(file);
        assertTrue(text.length() <= ResumeFileParsingService.MAX_TEXT_LENGTH);
        assertTrue(text.contains("aaa"));
    }

    @Test
    void extractText_contentBasedDetection_ignoresFilenameExtension() throws IOException {
        // PDF 字节命名为 .txt 且客户端 MIME 为 text/plain：按实际内容仍识别为 PDF 并成功解析
        byte[] pdf = ResumeFileFixtures.createPdf("Name: Bob Chen", "Skills: Java");
        MockMultipartFile file = new MockMultipartFile("file", "resume.txt", "text/plain", pdf);

        String text = service.extractText(file);
        assertTrue(text.contains("Name: Bob Chen"));
        assertTrue(text.contains("Skills: Java"));
    }

}
