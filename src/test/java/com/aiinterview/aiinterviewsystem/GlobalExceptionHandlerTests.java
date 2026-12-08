package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GlobalExceptionHandler 契约测试（standalone MockMvc，不依赖 Spring 上下文与数据库）：
 * 由测试控制器抛出真实异常类型，经真实 @RestControllerAdvice 链路转换，
 * 验证异常 → Result 响应的完整契约：
 * - HTTP 保持 200（项目约定：业务结果在 body.code）
 * - 业务异常 code 400 且保留原 message；专用处理器（AiServiceException）不被兜底覆盖
 * - 内部异常（IllegalStateException）与未预期异常 code 500，固定提示，
 *   响应体不得出现原始异常消息 / 内部状态值 / SQL / 密钥 / 堆栈，无 Spring 默认错误字段
 * - 框架级异常：类型不匹配 400 / 资源不存在 404 / 请求方式不支持 405
 */
class GlobalExceptionHandlerTests {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ThrowingTestController())
                .setControllerAdvice(new GlobalExceptionHandler(multipartProperties()))
                .build();
    }

    /** 与应用配置一致的 multipart 限额（Spring Framework 7 的超限异常不携带具体限额） */
    private static MultipartProperties multipartProperties() {
        MultipartProperties properties = new MultipartProperties();
        properties.setMaxFileSize(DataSize.ofMegabytes(10));
        properties.setMaxRequestSize(DataSize.ofMegabytes(12));
        return properties;
    }

    @Test
    void illegalArgumentException_keepsBusinessMessageWithCode400() throws Exception {
        mockMvc.perform(get("/test/business-error"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("用户不存在"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @Test
    void aiServiceException_isNotShadowedByCatchAllHandler() throws Exception {
        mockMvc.perform(get("/test/ai-error"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("AI调用失败：上游服务不可用"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @Test
    void illegalStateException_returnsStableErrorWithoutInternalDetails() throws Exception {
        mockMvc.perform(get("/test/illegal-state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("系统数据异常，请稍后重试"))
                .andExpect(jsonPath("$.data").value(nullValue()))
                // 原始异常消息与内部状态值不得出现在响应体任何位置
                .andExpect(content().string(not(containsString("CORRUPTED"))))
                .andExpect(content().string(not(containsString("序列化失败"))))
                .andExpect(content().string(not(containsString("会话状态数据异常"))))
                // 不得出现 Spring Boot 默认错误响应字段
                .andExpect(jsonPath("$.timestamp").doesNotExist())
                .andExpect(jsonPath("$.path").doesNotExist())
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void unexpectedException_returnsStableErrorWithoutSensitiveInfo() throws Exception {
        mockMvc.perform(get("/test/unexpected"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("系统繁忙，请稍后重试"))
                .andExpect(jsonPath("$.data").value(nullValue()))
                // SQL / 连接串 / 密钥 / 异常类名与堆栈片段不得泄露
                .andExpect(content().string(not(containsString("jdbc:mysql"))))
                .andExpect(content().string(not(containsString("password=secret"))))
                .andExpect(content().string(not(containsString("SELECT"))))
                .andExpect(content().string(not(containsString("NullPointerException"))))
                .andExpect(content().string(not(containsString("SecretKeyLoader"))))
                .andExpect(jsonPath("$.timestamp").doesNotExist())
                .andExpect(jsonPath("$.path").doesNotExist());
    }

    @Test
    void pathVariableTypeMismatch_returnsParamError400() throws Exception {
        mockMvc.perform(get("/test/mismatch/abc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("参数格式不正确"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @Test
    void wrongHttpMethod_returnsMethodNotSupported405() throws Exception {
        // /test/post-only 真实存在但只允许 POST：由 Spring MVC 映射层抛出异常
        mockMvc.perform(get("/test/post-only"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(405))
                .andExpect(jsonPath("$.message").value("请求方式不支持"));
    }

    @Test
    void noResourceFound_returnsNotFound404() throws Exception {
        // standalone MockMvc 无静态资源处理器，无法自然产生 NoResourceFoundException，
        // 此处由控制器抛出生产环境中同一异常类型，验证处理器对它的转换契约
        mockMvc.perform(get("/test/missing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("接口不存在"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @Test
    void maxUploadSizeExceeded_returnsUnifiedResultWithLimitMessage() throws Exception {
        // multipart 大小超限由真实 Servlet 容器在请求解析阶段抛出，MockMvc 不模拟该行为；
        // 此处由控制器抛出与生产环境一致的异常类型，验证处理器对它的转换契约。
        // 限额从应用配置（MultipartProperties）读取：Spring Framework 7 该异常不携带具体限额。
        mockMvc.perform(post("/test/upload-too-large"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message")
                        .value("文件大小超过上传限制（单文件最大 10MB / 整个请求最大 12MB），请精简后重试"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @Test
    void missingRequestPart_returnsUnifiedResultWithChineseMessage() throws Exception {
        // multipart 请求缺少文件字段时由参数解析抛出 MissingServletRequestPartException
        mockMvc.perform(post("/test/missing-part"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("缺少上传文件，请通过 file 字段上传简历文件"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @RestController
    static class ThrowingTestController {

        @GetMapping("/test/business-error")
        void businessError() {
            throw new IllegalArgumentException("用户不存在");
        }

        @GetMapping("/test/ai-error")
        void aiError() {
            throw new AiServiceException("AI调用失败：上游服务不可用");
        }

        @GetMapping("/test/illegal-state")
        void illegalState() {
            throw new IllegalStateException("会话状态数据异常：CORRUPTED，分析结果序列化失败");
        }

        @GetMapping("/test/unexpected")
        void unexpected() {
            throw new RuntimeException(
                    "jdbc:mysql://localhost:3306/ai_interview?password=secret SELECT * FROM user",
                    new NullPointerException("at com.aiinterview.internal.SecretKeyLoader"));
        }

        @GetMapping("/test/mismatch/{id}")
        void mismatch(@PathVariable Long id) {
        }

        @PostMapping("/test/post-only")
        void postOnly() {
        }

        @GetMapping("/test/missing")
        void missing() throws NoResourceFoundException {
            throw new NoResourceFoundException(HttpMethod.GET,
                    "No static resource /test/missing.", "/test/missing");
        }

        @PostMapping("/test/upload-too-large")
        void uploadTooLarge() {
            throw new MaxUploadSizeExceededException(10L * 1024 * 1024);
        }

        @PostMapping("/test/missing-part")
        void missingPart() throws MissingServletRequestPartException {
            throw new MissingServletRequestPartException("file");
        }
    }

}
