package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.client.AiOptions;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * DeepSeek HTTP 请求体序列化测试（不发起真实网络请求，不消耗真实 DeepSeek 额度）。
 *
 * <p>使用真实的 {@link DeepSeekApi} / {@link DeepSeekChatModel} 与 {@link MockRestServiceServer} 拦截请求，
 * 验证 Prompt 级 options 在最终 HTTP 请求体中的形态：
 * <ul>
 *   <li>指定请求级 maxTokens 时请求体包含 {@code "max_tokens":32768}；</li>
 *   <li>未指定时请求体<b>不包含</b> max_tokens 字段（保持旧两参数调用的请求参数）；</li>
 *   <li>model / temperature / response_format 在两种路径下均保持正确；</li>
 *   <li>两种路径均显式关闭 thinking（{@code "thinking":{"type":"disabled"}}）；</li>
 *   <li>两条路径的请求体字段集合只差 max_tokens 一个字段。</li>
 * </ul>
 *
 * <p>本测试只证明"本项目会序列化出该字段"，<b>不</b>证明 DeepSeek 服务端接受该取值，
 * 后者只能通过真实 API 调用来验证（不在本测试范围）。
 */
class DeepSeekChatModelRequestSerializationTests {

    private static final String COMPLETIONS_URL = "https://api.deepseek.com/chat/completions";

    private static final String RESPONSE_JSON = """
            {
              "id": "chatcmpl-test",
              "object": "chat.completion",
              "created": 1700000000,
              "model": "deepseek-flash",
              "choices": [
                {
                  "index": 0,
                  "message": {"role": "assistant", "content": "{\\"ok\\":true}"},
                  "finish_reason": "stop"
                }
              ],
              "usage": {"prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15}
            }
            """;

    private static final JsonMapper JSON_MAPPER = new JsonMapper();

    private MockRestServiceServer server;

    private DeepSeekChatModel chatModel;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.build();
        DeepSeekApi api = new DeepSeekApi(COMPLETIONS_URL, "https://api.deepseek.com/beta",
                restClient, WebClient.builder().build());
        chatModel = new DeepSeekChatModel(api,
                DeepSeekChatOptions.builder().build(),
                ToolCallingManager.builder().build(),
                new RetryTemplate(RetryPolicy.withMaxRetries(0)),
                ObservationRegistry.NOOP);
    }

    @Test
    @DisplayName("EVALUATION 请求体包含 max_tokens=32768，且原有模型参数不变")
    void requestWithMaxTokens_serializesMaxTokensField() {
        List<String> bodies = new ArrayList<>();
        server.expect(requestTo(COMPLETIONS_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string(containsString("\"max_tokens\":32768")))
                .andExpect(content().string(containsString("\"model\":\"deepseek-flash\"")))
                .andExpect(content().string(containsString("\"temperature\":0.2")))
                .andExpect(content().string(containsString("\"response_format\"")))
                .andExpect(content().string(containsString("\"thinking\":{\"type\":\"disabled\"}")))
                .andExpect(captureBody(bodies))
                .andRespond(withSuccess(RESPONSE_JSON, MediaType.APPLICATION_JSON));

        ChatResponse response = chatModel.call(prompt(AiOptions.jsonObjectOptions(32768)));

        server.verify();
        assertEquals("{\"ok\":true}", response.getResult().getOutput().getText());
        assertTrue(bodies.get(0).contains("\"max_tokens\":32768"));
    }

    @Test
    @DisplayName("未指定输出预算的请求体不包含 max_tokens 字段")
    void requestWithoutMaxTokens_omitsMaxTokensField() {
        server.expect(requestTo(COMPLETIONS_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(not(containsString("max_tokens"))))
                .andExpect(content().string(containsString("\"model\":\"deepseek-flash\"")))
                .andExpect(content().string(containsString("\"temperature\":0.2")))
                .andExpect(content().string(containsString("\"response_format\"")))
                .andExpect(content().string(containsString("\"thinking\":{\"type\":\"disabled\"}")))
                .andRespond(withSuccess(RESPONSE_JSON, MediaType.APPLICATION_JSON));

        ChatResponse response = chatModel.call(prompt(AiOptions.jsonObjectOptions()));

        server.verify();
        assertEquals("{\"ok\":true}", response.getResult().getOutput().getText());
    }

    @Test
    @DisplayName("两条路径的请求体字段集合只差 max_tokens，未引入其他参数变化")
    void requestWithMaxTokens_onlyAddsMaxTokensField() {
        List<String> bodies = new ArrayList<>();
        server.expect(requestTo(COMPLETIONS_URL))
                .andExpect(captureBody(bodies))
                .andRespond(withSuccess(RESPONSE_JSON, MediaType.APPLICATION_JSON));
        server.expect(requestTo(COMPLETIONS_URL))
                .andExpect(captureBody(bodies))
                .andRespond(withSuccess(RESPONSE_JSON, MediaType.APPLICATION_JSON));

        chatModel.call(prompt(AiOptions.jsonObjectOptions(32768)));
        chatModel.call(prompt(AiOptions.jsonObjectOptions()));

        server.verify();
        Set<String> withBudget = fieldNames(bodies.get(0));
        Set<String> withoutBudget = fieldNames(bodies.get(1));
        Set<String> expected = new TreeSet<>(withoutBudget);
        expected.add("max_tokens");
        assertEquals(expected, withBudget, "带预算请求体只应多出 max_tokens 字段");
    }

    private static org.springframework.test.web.client.RequestMatcher captureBody(List<String> bodies) {
        return request -> bodies.add(((MockClientHttpRequest) request).getBodyAsString(StandardCharsets.UTF_8));
    }

    private static Set<String> fieldNames(String body) {
        JsonNode root = JSON_MAPPER.readTree(body);
        Set<String> names = new TreeSet<>();
        Iterator<String> iterator = root.propertyNames().iterator();
        while (iterator.hasNext()) {
            names.add(iterator.next());
        }
        return names;
    }

    private static Prompt prompt(ChatOptions options) {
        return new Prompt(List.of(new SystemMessage("system"), new UserMessage("user")), options);
    }

}
