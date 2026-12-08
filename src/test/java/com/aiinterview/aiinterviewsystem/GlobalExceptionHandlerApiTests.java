package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.support.AiTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 在真实 Spring MVC 上下文（Boot 静态资源链 + RequestMapping 映射）中验证
 * GlobalExceptionHandler 对框架级异常的处理，确认路由行为未被误改变：
 * - 未知路径：自然产生 NoResourceFoundException → 统一 Result 404（而非 Spring Boot 默认错误 JSON）
 * - 真实端点用错误 HTTP 方法：自然产生 HttpRequestMethodNotSupportedException → Result 405
 * - 真实端点路径参数类型错误：自然产生 MethodArgumentTypeMismatchException → Result 400
 *
 * 本类只读不写：上述请求均在进入 Controller / Mapper 之前被处理，不产生数据库写操作。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AiTestConfig.class)
@TestPropertySource(properties = "spring.ai.deepseek.api-key=test-key")
class GlobalExceptionHandlerApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void unknownPath_isHandledAsResult404() throws Exception {
        mockMvc.perform(get("/api/definitely-not-exist-path"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("接口不存在"))
                .andExpect(jsonPath("$.timestamp").doesNotExist());
    }

    @Test
    void wrongHttpMethod_onRealEndpoint_isHandledAsResult405() throws Exception {
        // POST /interview-sessions/{id}/start 只允许 POST
        mockMvc.perform(get("/interview-sessions/1/start"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(405))
                .andExpect(jsonPath("$.message").value("请求方式不支持"));
    }

    @Test
    void pathVariableTypeMismatch_onRealEndpoint_isHandledAsResult400() throws Exception {
        // /interview-sessions/{id} 的 {id} 为 Long，传入非数字
        mockMvc.perform(get("/interview-sessions/abc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("参数格式不正确"));
    }

}
