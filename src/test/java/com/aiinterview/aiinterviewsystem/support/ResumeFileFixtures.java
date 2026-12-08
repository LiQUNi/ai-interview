package com.aiinterview.aiinterviewsystem.support;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * 简历文件测试夹具：用 PDFBox / POI 在测试内实时生成小型 PDF / DOCX 字节流，
 * 供文件解析（ResumeFileParsingServiceTests）与上传（ResumeUploadApiTests）共用。
 * 不依赖用户本地文件与外部网络，可重复执行；不产生二进制文件入库。
 */
public final class ResumeFileFixtures {

    private ResumeFileFixtures() {
    }

    /** 文本 PDF（Standard14 字体，仅支持 ASCII；空参生成无文本层的空白页 PDF） */
    public static byte[] createPdf(String... lines) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            if (lines.length > 0) {
                try (PDPageContentStream content = new PDPageContentStream(
                        document, page, PDPageContentStream.AppendMode.OVERWRITE, true, true)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    content.newLineAtOffset(50, 750);
                    for (String line : lines) {
                        content.showText(line);
                        content.newLineAtOffset(0, -20);
                    }
                    content.endText();
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    /** DOCX（每段一个段落；调用方需控制单段长度在 XWPFRun 单段上限内） */
    public static byte[] createDocx(String... paragraphs) throws IOException {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String paragraph : paragraphs) {
                document.createParagraph().createRun().setText(paragraph);
            }
            document.write(out);
            return out.toByteArray();
        }
    }

}
