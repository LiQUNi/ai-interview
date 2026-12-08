package com.aiinterview.aiinterviewsystem.service.resume;

import lombok.extern.slf4j.Slf4j;
import org.apache.tika.config.TikaConfig;
import org.apache.tika.detect.Detector;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.util.Set;

/**
 * 简历文件解析服务：上传文件（PDF / DOCX）→ 纯文本。
 *
 * <p>职责边界：本服务只负责文件校验与文本提取，不做任何 AI 分析；
 * 内容理解由 {@code ResumeAnalysisAiService} + AiProvider 承担，二者不混淆。
 *
 * <p>校验规则（全部为服务端权威校验，不依赖扩展名或客户端声明的 MIME）：
 * <ul>
 * <li>空文件拒绝</li>
 * <li>通过 Tika Detector 按文件实际内容检测类型，仅允许 PDF 与 DOCX</li>
 * <li>提取结果为空/仅空白（如无文本层的扫描版 PDF，不支持 OCR）时拒绝</li>
 * <li>文本超过 {@value #MAX_TEXT_LENGTH} 字符时明确报错，不做静默截断</li>
 * </ul>
 *
 * <p>异常约定：所有失败路径抛出 {@link IllegalArgumentException}，
 * 由既有统一异常处理转换为 code 400 响应，不新增异常体系。
 *
 * <p>资源与线程安全：{@link TikaConfig} 初始化较重，仅在单例 Bean 构造时执行一次，
 * 并共享线程安全的 {@link Detector}；Parser 每次调用创建新实例
 * （Tika 解析器跨线程共享无官方保证），输入流经 try-with-resources 关闭。
 *
 * <p>日志：只记录检测类型与失败原因，禁止记录文件名与简历原文（敏感信息）。
 */
@Slf4j
@Service
public class ResumeFileParsingService {

    /** 支持的文件类型（按文件实际内容检测，与扩展名/客户端 MIME 无关） */
    private static final Set<MediaType> SUPPORTED_MEDIA_TYPES = Set.of(
            MediaType.application("pdf"),
            MediaType.application("vnd.openxmlformats-officedocument.wordprocessingml.document"));

    /**
     * 提取文本长度上限（UTF-16 code unit）：与手动录入 DTO 的 @Size 一致，
     * 并衔接 resume.content(TEXT 65535 字节) 容量（16000 × 4 字节 = 64000 < 65535），
     * 超出报错不截断。
     */
    static final int MAX_TEXT_LENGTH = 16_000;

    private final TikaConfig tikaConfig;

    private final Detector detector;

    public ResumeFileParsingService() {
        this.tikaConfig = TikaConfig.getDefaultConfig();
        this.detector = tikaConfig.getDetector();
    }

    /**
     * 解析简历文件并提取纯文本。
     *
     * @param file 上传的文件（PDF / DOCX）
     * @return 提取出的简历文本，非空
     * @throws IllegalArgumentException 文件为空 / 类型不支持 / 文件损坏或无法解析 / 无文本内容 / 内容过长
     */
    public String extractText(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件为空，请上传有效的简历文件");
        }
        String text;
        try (TikaInputStream input = TikaInputStream.get(file.getInputStream())) {
            MediaType detectedType = detector.detect(input, new Metadata());
            if (!SUPPORTED_MEDIA_TYPES.contains(detectedType)) {
                log.warn("简历文件类型不支持，检测类型: {}", detectedType);
                throw new IllegalArgumentException(
                        "仅支持 PDF 和 Word(.docx) 格式的简历文件，检测到文件类型：" + detectedType);
            }
            text = parseText(input);
        } catch (IOException e) {
            log.warn("简历文件读取失败", e);
            throw new IllegalArgumentException("文件读取失败，请确认文件未损坏", e);
        }
        return text;
    }

    /**
     * 文本提取：每次调用创建新的 Parser 实例，提取上限 {@value #MAX_TEXT_LENGTH} 字符。
     * 超限时 Tika 抛出 WriteLimitReachedException（可能被解析器包装），
     * 经 {@link WriteLimitReachedException#isWriteLimitReached} 识别后转为明确的中文报错。
     */
    private String parseText(TikaInputStream input) {
        BodyContentHandler handler = new BodyContentHandler(MAX_TEXT_LENGTH);
        try {
            new AutoDetectParser(tikaConfig).parse(input, handler, new Metadata(), new ParseContext());
        } catch (SAXException e) {
            throw toParseFailure(e);
        } catch (TikaException | IOException e) {
            throw toParseFailure(e);
        }
        String text = handler.toString();
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(
                    "未能从文件中提取到文本内容，请确认文件为文字版 PDF 或 Word（扫描件暂不支持）");
        }
        return text;
    }

    /** 解析异常统一转换：写上限触发时给出超长提示，其余为损坏/无法解析提示 */
    private IllegalArgumentException toParseFailure(Exception e) {
        if (WriteLimitReachedException.isWriteLimitReached(e)) {
            return new IllegalArgumentException(
                    "简历内容过长（超过 " + MAX_TEXT_LENGTH + " 字符），请精简后重试");
        }
        log.warn("简历文件解析失败", e);
        return new IllegalArgumentException("文件无法解析，可能已损坏或格式异常");
    }

}
