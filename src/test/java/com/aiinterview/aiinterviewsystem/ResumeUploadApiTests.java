package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.entity.Resume;
import com.aiinterview.aiinterviewsystem.entity.ResumeAnalysis;
import com.aiinterview.aiinterviewsystem.mapper.ResumeAnalysisMapper;
import com.aiinterview.aiinterviewsystem.mapper.ResumeMapper;
import com.aiinterview.aiinterviewsystem.support.AiCallLogTestCleaner;
import com.aiinterview.aiinterviewsystem.support.AiTestConfig;
import com.aiinterview.aiinterviewsystem.support.FakeChatModel;
import com.aiinterview.aiinterviewsystem.support.ResumeFileFixtures;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 简历文件上传 API 集成测试（multipart → 解析 → 复用文本创建链路）：
 * - 上传成功：PDF / DOCX 提取文本入库（非文件二进制）、响应与文本创建一致、分析结果为空、
 *   随后可通过既有分析接口配合 Fake AI 完成分析
 * - 失败场景：缺少文件 / 空文件 / 不支持格式 / 伪造扩展名 / 损坏 / 无文本层 / 超长，
 *   均返回 code 400 与明确中文提示，且不创建任何 resume 记录
 * - 认证与隔离：未认证 401；用户 B 无法列表/详情/分析用户 A 上传的简历
 * multipart 大小超限（容器行为）由 GlobalExceptionHandlerTests 的异常处理器契约测试覆盖，
 * MockMvc 不模拟真实 Servlet 容器的限制行为。
 * 测试全程使用 FakeChatModel，不调用真实 AI 与外部服务。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
// 假 Key 供 FakeChatModel 场景通过 DeepSeekAiProvider 的 Key 检查；不会发起真实外部调用
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
@Transactional
class ResumeUploadApiTests {

    private static final String VALID_RESUME_JSON = """
            {
              "summary": "5年后端开发经验的Java工程师，熟悉分布式系统",
              "skills": ["Java", "Spring Boot", "MySQL", "Redis"],
              "experiences": [
                {"company": "某科技公司", "position": "高级后端工程师", "duration": "2022-2025", "description": "负责订单系统开发"}
              ],
              "projects": [
                {"name": "订单系统重构", "description": "重构核心订单链路", "responsibilities": ["设计分库分表方案"], "techStack": ["Java", "MySQL"], "highlights": ["QPS提升3倍"]}
              ],
              "evidence": [
                {"skill": "Java", "detail": "主导订单系统重构，QPS提升3倍"}
              ]
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FakeChatModel fakeChatModel;

    @Autowired
    private ResumeMapper resumeMapper;

    @Autowired
    private ResumeAnalysisMapper resumeAnalysisMapper;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private AiCallLogTestCleaner aiCallLogTestCleaner;

    private String token;

    private Long currentUserId;

    @AfterEach
    void cleanupAiCallLogs() {
        // AI 调用日志由 REQUIRES_NEW 独立提交，不随本类 @Transactional 回滚；
        // 清理同样必须在独立事务中执行（直接删除会随测试事务回滚而失效）
        aiCallLogTestCleaner.deleteForUser(currentUserId);
    }

    @BeforeEach
    void setUp() throws Exception {
        fakeChatModel.reset();
        JsonNode user = registerAndLogin("resume_upload_" + System.nanoTime());
        token = user.get("token").asText();
        currentUserId = user.get("userId").asLong();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(currentUserId, null, List.of()));
    }

    private JsonNode registerAndLogin(String username) throws Exception {
        mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", username, "password", "123456"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        MvcResult login = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "username", username, "password", "123456"))))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(login.getResponse().getContentAsString()).get("data");
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    private MockMultipartHttpServletRequestBuilder upload(MockMultipartFile file) {
        // Spring Framework 7 中 multipart builder 与普通 builder 基类不同，认证头直接追加
        return multipart("/resumes/upload").file(file).header("Authorization", "Bearer " + token);
    }

    private String uploadAndGetId(MockMultipartFile file) throws Exception {
        MvcResult result = mockMvc.perform(upload(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").isNotEmpty())
                .andReturn();
        return jsonMapper.readTree(result.getResponse().getContentAsString()).get("data").get("id").asText();
    }

    private long countCurrentUserResumes() {
        return resumeMapper.selectCount(new LambdaQueryWrapper<Resume>()
                .eq(Resume::getUserId, currentUserId)
                .eq(Resume::getDeleted, 0));
    }

    // ============ A. 上传成功 ============

    @Test
    void upload_validPdf_createsResumeWithExtractedText() throws Exception {
        byte[] pdf = ResumeFileFixtures.createPdf(
                "Name: Alice Zhang",
                "Position: Java Backend Engineer",
                "Skills: Java, Spring Boot, MySQL");

        mockMvc.perform(upload(new MockMultipartFile("file", "resume.pdf", "application/pdf", pdf)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value(currentUserId))
                .andExpect(jsonPath("$.data.content").value(containsString("Alice Zhang")))
                .andExpect(jsonPath("$.data.content").value(containsString("Java Backend Engineer")))
                // 新创建的简历没有分析结果，与文本创建响应行为一致
                .andExpect(jsonPath("$.data.latestAnalysis").isEmpty())
                // 新建简历必然是待解析状态
                .andExpect(jsonPath("$.data.status").value(0))
                .andReturn();
    }

    @Test
    void upload_validPdf_persistsExtractedTextNotBinary() throws Exception {
        byte[] pdf = ResumeFileFixtures.createPdf(
                "Name: Alice Zhang",
                "Position: Java Backend Engineer");

        String resumeId = uploadAndGetId(new MockMultipartFile("file", "resume.pdf", "application/pdf", pdf));

        // 数据库保存的是提取出的文本，而不是文件二进制
        Resume saved = resumeMapper.selectById(resumeId);
        assertTrue(saved.getContent().contains("Alice Zhang"), "入库内容应包含提取文本");
        assertFalse(saved.getContent().contains("%PDF"), "入库内容不得包含 PDF 二进制标记");
        assertEquals(0, resumeAnalysisMapper.selectCount(
                new LambdaQueryWrapper<ResumeAnalysis>().eq(ResumeAnalysis::getResumeId, saved.getId())),
                "上传不应触发 AI 分析，不得有分析记录");
    }

    @Test
    void upload_validDocx_createsResumeWithExtractedText() throws Exception {
        byte[] docx = ResumeFileFixtures.createDocx("姓名：李四", "岗位：后端开发工程师", "技能：Java、Spring Boot、MySQL");

        String resumeId = uploadAndGetId(new MockMultipartFile("file", "resume.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", docx));

        Resume saved = resumeMapper.selectById(resumeId);
        assertTrue(saved.getContent().contains("姓名：李四"));
        assertTrue(saved.getContent().contains("技能：Java、Spring Boot、MySQL"));
    }

    @Test
    void upload_thenAnalyze_completesExistingAnalysisFlow() throws Exception {
        byte[] pdf = ResumeFileFixtures.createPdf("Name: Alice Zhang", "Skills: Java, Spring Boot");
        String resumeId = uploadAndGetId(new MockMultipartFile("file", "resume.pdf", "application/pdf", pdf));

        fakeChatModel.respondWith(VALID_RESUME_JSON);
        mockMvc.perform(authorized(post("/resumes/" + resumeId + "/analyze")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(1))
                .andExpect(jsonPath("$.data.analysisResult.summary").value(containsString("后端")));

        // 上传 → 分析 完整链路：任务状态 0 → 1 → 2
        assertEquals(2, resumeMapper.selectById(resumeId).getStatus());
    }

    // ============ B. 失败场景（均不得创建 resume 记录） ============

    @Test
    void upload_missingFilePart_rejected() throws Exception {
        mockMvc.perform(multipart("/resumes/upload").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("缺少上传文件")));
        assertEquals(0, countCurrentUserResumes());
    }

    @Test
    void upload_emptyFile_rejected() throws Exception {
        MockMultipartFile empty = new MockMultipartFile("file", "resume.pdf", "application/pdf", new byte[0]);
        mockMvc.perform(upload(empty))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("文件为空")));
        assertEquals(0, countCurrentUserResumes());
    }

    @Test
    void upload_unsupportedTxt_rejected() throws Exception {
        MockMultipartFile txt = new MockMultipartFile("file", "resume.txt", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(upload(txt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("仅支持 PDF 和 Word(.docx)")));
        assertEquals(0, countCurrentUserResumes());
    }

    @Test
    void upload_fakePdfExtension_rejected() throws Exception {
        // 纯文本内容伪装成 .pdf：按实际内容检测拒绝
        MockMultipartFile fake = new MockMultipartFile("file", "resume.pdf", "application/pdf",
                "not a real pdf content".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(upload(fake))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("仅支持 PDF 和 Word(.docx)")));
        assertEquals(0, countCurrentUserResumes());
    }

    @Test
    void upload_corruptPdf_rejected() throws Exception {
        byte[] corrupt = "%PDF-1.4\nnot a real pdf content\n".repeat(4).getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "resume.pdf", "application/pdf", corrupt);
        mockMvc.perform(upload(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("无法解析")));
        assertEquals(0, countCurrentUserResumes());
    }

    @Test
    void upload_pdfWithoutTextLayer_rejected() throws Exception {
        byte[] blank = ResumeFileFixtures.createPdf();
        MockMultipartFile file = new MockMultipartFile("file", "scan.pdf", "application/pdf", blank);
        mockMvc.perform(upload(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("未能从文件中提取到文本内容")));
        assertEquals(0, countCurrentUserResumes());
    }

    @Test
    void upload_overTextLength_rejected() throws Exception {
        // 6 段 × 3500 字符 = 21000 字符 > 16000 上限
        byte[] longDocx = ResumeFileFixtures.createDocx("a".repeat(3500), "b".repeat(3500), "c".repeat(3500),
                "d".repeat(3500), "e".repeat(3500), "f".repeat(3500));
        MockMultipartFile file = new MockMultipartFile("file", "long.docx", "application/octet-stream", longDocx);
        mockMvc.perform(upload(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("简历内容过长")));
        assertEquals(0, countCurrentUserResumes());
    }

    @Test
    void upload_justOverTextLength_rejected() throws Exception {
        // 4 段 × 4200 = 16800 字符（略超 16000）：验证上限确实按 16000 生效，且不落库
        byte[] slightlyLong = ResumeFileFixtures.createDocx(
                "a".repeat(4200), "b".repeat(4200), "c".repeat(4200), "d".repeat(4200));
        MockMultipartFile file = new MockMultipartFile("file", "slightly-long.docx",
                "application/octet-stream", slightlyLong);
        mockMvc.perform(upload(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("简历内容过长")));
        assertEquals(0, countCurrentUserResumes());
    }

    // ============ C. 认证与隔离 ============

    @Test
    void upload_withoutToken_rejected() throws Exception {
        byte[] pdf = ResumeFileFixtures.createPdf("Name: Alice Zhang");
        // 测试基础设施为每个 MockMvc 请求默认携带有效认证头（TestSecurityAutoConfiguration），
        // 此处用空 Authorization 覆盖默认值并清空认证上下文，还原真实请求的未认证状态
        SecurityContextHolder.clearContext();
        try {
            mockMvc.perform(multipart("/resumes/upload")
                            .file(new MockMultipartFile("file", "resume.pdf", "application/pdf", pdf))
                            .header("Authorization", ""))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(401))
                    .andExpect(jsonPath("$.message").value("未认证，请先登录"));
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertEquals(0, countCurrentUserResumes());
    }

    @Test
    void upload_isolation_userBCannotAccessUserAUploadedResume() throws Exception {
        byte[] pdf = ResumeFileFixtures.createPdf("Name: Alice Zhang");
        String resumeId = uploadAndGetId(new MockMultipartFile("file", "resume.pdf", "application/pdf", pdf));
        JsonNode userB = registerAndLogin("resume_upload_b_" + System.nanoTime());
        String tokenB = userB.get("token").asText();

        // 用户 B 列表不含用户 A 上传的简历
        MvcResult listResult = mockMvc.perform(get("/resumes")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        for (JsonNode item : jsonMapper.readTree(listResult.getResponse().getContentAsString()).get("data")) {
            assertFalse(item.get("id").asText().equals(resumeId), "用户B列表不得包含用户A上传的简历");
        }

        // 用户 B 无法查看 / 分析用户 A 的简历
        mockMvc.perform(get("/resumes/" + resumeId)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("简历不存在"));
        mockMvc.perform(post("/resumes/" + resumeId + "/analyze")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("简历不存在"));
        // 越权分析不得触发 AI 调用、不得写入分析记录
        assertEquals(0, fakeChatModel.getCallCount(), "越权分析不得触发 AI 调用");
        assertEquals(0, resumeAnalysisMapper.selectCount(
                        new LambdaQueryWrapper<ResumeAnalysis>()
                                .eq(ResumeAnalysis::getResumeId, Long.valueOf(resumeId))),
                "越权分析不得写入分析记录");
    }

}
