package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.dto.CreateJobDescriptionDTO;
import com.aiinterview.aiinterviewsystem.entity.JobDescription;
import com.aiinterview.aiinterviewsystem.entity.JobDescriptionVersion;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionMapper;
import com.aiinterview.aiinterviewsystem.mapper.JobDescriptionVersionMapper;
import com.aiinterview.aiinterviewsystem.service.JobDescriptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * JD 基础业务链路集成测试。
 * 使用真实 MySQL（需通过 local profile 或环境变量提供数据库密码），
 * 每个测试方法在事务内执行并在结束后回滚，不产生残留数据。
 * 每个用例注册独立用户并以其 token 访问，归属用户完全来自认证上下文。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class JobDescriptionApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JobDescriptionMapper jobDescriptionMapper;

    @Autowired
    private JobDescriptionVersionMapper jobDescriptionVersionMapper;

    @Autowired
    private JobDescriptionService jobDescriptionService;

    private String token;

    private Long currentUserId;

    @BeforeEach
    void setUpAuthContext() throws Exception {
        String username = "jd_test_" + System.nanoTime();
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
        JsonNode body = jsonMapper.readTree(login.getResponse().getContentAsString());
        token = body.get("data").get("token").asText();
        currentUserId = body.get("data").get("userId").asLong();
        // 直接调用 Service 的用例也使用同一用户
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(currentUserId, null, List.of()));
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    @Test
    void createJobDescription_success() throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "title", "Java后端开发工程师",
                "content", "负责核心业务系统开发，要求熟悉 Spring Boot、MySQL。"));

        mockMvc.perform(authorized(post("/job-descriptions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").isNotEmpty())
                .andExpect(jsonPath("$.data.userId").value(currentUserId))
                .andExpect(jsonPath("$.data.latestVersion.version").value(1))
                .andExpect(jsonPath("$.data.latestVersion.title").value("Java后端开发工程师"))
                .andExpect(jsonPath("$.data.latestVersion.status").value(0));
    }

    @Test
    void createJobDescription_persistsTwoTables() throws Exception {
        CreateJobDescriptionDTO dto = new CreateJobDescriptionDTO();
        dto.setTitle("数据开发工程师");
        dto.setContent("负责数据仓库建设，要求熟悉 SQL、Flink。");
        var vo = jobDescriptionService.createJobDescription(dto);

        JobDescription jd = jobDescriptionMapper.selectById(vo.getId());
        org.junit.jupiter.api.Assertions.assertNotNull(jd);
        org.junit.jupiter.api.Assertions.assertEquals(0, jd.getDeleted());
        // 归属用户等于认证上下文中的用户
        org.junit.jupiter.api.Assertions.assertEquals(currentUserId, jd.getUserId());

        JobDescriptionVersion version = jobDescriptionVersionMapper.selectById(vo.getLatestVersion().getId());
        org.junit.jupiter.api.Assertions.assertNotNull(version);
        org.junit.jupiter.api.Assertions.assertEquals(vo.getId(), version.getJobDescriptionId());
        org.junit.jupiter.api.Assertions.assertEquals(1, version.getVersion());
        org.junit.jupiter.api.Assertions.assertEquals(0, version.getStatus());
    }

    @Test
    void createJobDescription_missingTitle_rejected() throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "content", "没有标题的JD"));

        mockMvc.perform(authorized(post("/job-descriptions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void createJobDescription_blankContent_rejected() throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of(
                "title", "前端开发工程师",
                "content", " "));

        mockMvc.perform(authorized(post("/job-descriptions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void getJobDescription_success() throws Exception {
        CreateJobDescriptionDTO dto = new CreateJobDescriptionDTO();
        dto.setTitle("算法工程师");
        dto.setContent("负责推荐算法研发，要求熟悉机器学习。");
        var created = jobDescriptionService.createJobDescription(dto);

        mockMvc.perform(authorized(get("/job-descriptions/" + created.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(created.getId()))
                .andExpect(jsonPath("$.data.latestVersion.content").value("负责推荐算法研发，要求熟悉机器学习。"));
    }

    @Test
    void getJobDescription_notFound() throws Exception {
        mockMvc.perform(authorized(get("/job-descriptions/999999")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("JD不存在"));
    }

    @Test
    void listJobDescriptions_success() throws Exception {
        CreateJobDescriptionDTO dto1 = new CreateJobDescriptionDTO();
        dto1.setTitle("JD-A");
        dto1.setContent("内容A");
        jobDescriptionService.createJobDescription(dto1);

        CreateJobDescriptionDTO dto2 = new CreateJobDescriptionDTO();
        dto2.setTitle("JD-B");
        dto2.setContent("内容B");
        jobDescriptionService.createJobDescription(dto2);

        mockMvc.perform(authorized(get("/job-descriptions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].latestVersion.title").value("JD-B"))
                .andExpect(jsonPath("$.data[1].latestVersion.title").value("JD-A"));
    }

    @Test
    void createJobDescription_malformedBody_rejected() throws Exception {
        mockMvc.perform(authorized(post("/job-descriptions"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("not-a-json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

}
