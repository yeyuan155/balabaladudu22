package com.tablehub.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tablehub.domain.AppUser;
import com.tablehub.repo.UserRepository;
import com.tablehub.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 学生「激活码 + 密码」模式：未激活拒绝、激活设密、密码登录、错密拒绝、重发激活码让旧密码失效。
 * 用内存库跑，不碰真实 data/。
 */
@SpringBootTest(properties = "app.auth.student-login-mode=password")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StudentPasswordModeTest {

    private static final String ADMIN = "pwd-admin";
    private static final String ADMIN_PWD = "PwdAdmin1234";
    private static final String STUDENT_NO = "20260002";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AuthService authService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM t_app_user WHERE username = ?", ADMIN);
        jdbc.update("DELETE FROM t_roster WHERE student_no = ?", STUDENT_NO);
        jdbc.update("INSERT INTO t_roster (name, student_no, subjects, subject_ids, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                "密码学生", STUDENT_NO, "管理学", "");
        AppUser admin = new AppUser();
        admin.setUsername(ADMIN);
        admin.setName("密码管理者");
        admin.setPasswordHash(authService.hashPassword(ADMIN_PWD));
        admin.setRole(AppUser.ROLE_ADMIN);
        admin.setEnabled(Boolean.TRUE);
        userRepository.save(admin);
    }

    @Test
    void 登录页能读到password模式() throws Exception {
        mvc.perform(get("/api/auth/mode"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.studentLoginMode").value("password"));
    }

    @Test
    void 未激活不能只凭学号登录() throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("studentNo", STUDENT_NO, "password", ""))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403))
                .andReturn();
        assertTrue(body(result).contains("激活码"), body(result));
    }

    @Test
    void 激活码设密后可登录_重发激活码让旧密码失效() throws Exception {
        String adminToken = login(ADMIN, ADMIN_PWD, 0);
        long rosterId = jdbc.queryForObject(
                "SELECT id FROM t_roster WHERE student_no = ?", Long.class, STUDENT_NO);

        // 管理者发激活码
        String code = objectMapper.readTree(mvc.perform(post("/api/admin/roster/" + rosterId + "/activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("code").asText();
        assertNotNull(code);
        assertTrue(code.length() >= 6, code);

        // 弱口令被拒
        mvc.perform(post("/api/auth/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("studentNo", STUDENT_NO, "code", code, "password", "12345678"))))
                .andExpect(jsonPath("$.code").value(400));

        // 正确的码 + 强口令：直接拿到登录态
        String token = objectMapper.readTree(mvc.perform(post("/api/auth/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("studentNo", STUDENT_NO, "code", code, "password", "Stu12345678"))))
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
        assertTrue(token.length() > 20);

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.username").value(STUDENT_NO));

        // 密码登录可用，错密码 401
        login(STUDENT_NO, "Stu12345678", 0);
        login(STUDENT_NO, "Wrong12345678", 401);

        // 同一个码不能再用第二次
        mvc.perform(post("/api/auth/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("studentNo", STUDENT_NO, "code", code, "password", "Stu87654321"))))
                .andExpect(jsonPath("$.code").value(400));

        // 重发激活码：旧密码立即失效（回到「未激活」），旧令牌也作废
        String newCode = objectMapper.readTree(mvc.perform(post("/api/admin/roster/" + rosterId + "/activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("code").asText();
        login(STUDENT_NO, "Stu12345678", 403);
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());

        // 新码重新设密后立即拿到登录态（此账号已累计失败次数，再走登录会先要验证码，这里直接用激活返回的令牌验证）
        String freshToken = objectMapper.readTree(mvc.perform(post("/api/auth/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("studentNo", STUDENT_NO, "code", newCode, "password", "Stu22334455"))))
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + freshToken))
                .andExpect(jsonPath("$.data.username").value(STUDENT_NO));
    }

    @Test
    void 学生不能调用本机程序打开与批量检索() throws Exception {
        String adminToken = login(ADMIN, ADMIN_PWD, 0);
        long rosterId = jdbc.queryForObject(
                "SELECT id FROM t_roster WHERE student_no = ?", Long.class, STUDENT_NO);
        String code = objectMapper.readTree(mvc.perform(post("/api/admin/roster/" + rosterId + "/activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("code").asText();
        String token = objectMapper.readTree(mvc.perform(post("/api/auth/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("studentNo", STUDENT_NO, "code", code, "password", "Stu33445566"))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();

        mvc.perform(post("/api/search/open").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":1,\"sheetId\":1}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/search/batch").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"rows\":[]}"))
                .andExpect(status().isForbidden());
    }

    private String login(String account, String password, int expectedCode) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("studentNo", account, "password", password))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(expectedCode))
                .andReturn();
        if (expectedCode != 0) {
            return null;
        }
        JsonNode node = objectMapper.readTree(body(result));
        return node.path("data").path("token").asText();
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
