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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 接口冒烟：登录、鉴权边界、改密后旧令牌失效、错误不泄露内部信息、CORS 与安全头。
 * 用内存库跑，不碰真实 data/。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiSmokeTest {

    private static final String ADMIN = "smoke-admin";
    private static final String ADMIN_PWD = "Smoke1234";
    private static final String STUDENT_NO = "20260001";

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
        jdbc.update("DELETE FROM t_app_user WHERE username IN (?, ?)", ADMIN, STUDENT_NO);
        jdbc.update("DELETE FROM t_roster WHERE student_no = ?", STUDENT_NO);
        jdbc.update("INSERT INTO t_roster (name, student_no, subjects, subject_ids, created_at, updated_at)"
                + " VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                "冒烟学生", STUDENT_NO, "管理学", "");
        AppUser admin = new AppUser();
        admin.setUsername(ADMIN);
        admin.setName("冒烟管理者");
        admin.setPasswordHash(authService.hashPassword(ADMIN_PWD));
        admin.setRole(AppUser.ROLE_ADMIN);
        admin.setEnabled(Boolean.TRUE);
        userRepository.save(admin);
    }

    @Test
    void 健康检查不需要登录并带安全响应头() throws Exception {
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    void 未登录访问接口返回401() throws Exception {
        mvc.perform(get("/api/search").param("q", "管理"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void 学生凭学号登录_且不能改密也不能进后台() throws Exception {
        String token = login(STUDENT_NO, "");
        assertNotNull(token);

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value(STUDENT_NO));

        String body = mvc.perform(post("/api/auth/password")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"\",\"newPassword\":\"Student12\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("学号登记登录"), body);

        mvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void 管理者可以自己改密_改完旧令牌立即失效() throws Exception {
        String token = login(ADMIN, ADMIN_PWD);

        // 弱口令被拒
        mvc.perform(post("/api/auth/password")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"" + ADMIN_PWD + "\",\"newPassword\":\"12345678\"}"))
                .andExpect(jsonPath("$.code").value(400));

        // 原密码错被拒
        mvc.perform(post("/api/auth/password")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"Wrong1234\",\"newPassword\":\"Changed1234\"}"))
                .andExpect(jsonPath("$.code").value(400));

        mvc.perform(post("/api/auth/password")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"" + ADMIN_PWD + "\",\"newPassword\":\"Changed1234\"}"))
                .andExpect(jsonPath("$.code").value(0));

        // 改密后旧令牌作废
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());

        // 新口令可登录
        String newToken = login(ADMIN, "Changed1234");
        assertNotNull(newToken);
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + newToken))
                .andExpect(jsonPath("$.code").value(0));
        // 把口令改回去，保证用例可重复执行
        mvc.perform(post("/api/auth/password")
                        .header("Authorization", "Bearer " + newToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"Changed1234\",\"newPassword\":\"" + ADMIN_PWD + "\"}"))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void 参数类型错误返回400且不泄露内部异常原文() throws Exception {
        String token = login(ADMIN, ADMIN_PWD);
        String body = mvc.perform(get("/api/tables/abc").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("参数格式不对"), body);
        assertFalse(body.contains("java.lang"), body);
        assertFalse(body.contains("Failed to convert"), body);
    }

    @Test
    void 不存在的接口返回404通用文案() throws Exception {
        String token = login(ADMIN, ADMIN_PWD);
        mvc.perform(get("/api/not-exist").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("接口不存在"));
    }

    @Test
    void 跨域只放行白名单来源() throws Exception {
        MvcResult allowed = mvc.perform(options("/api/auth/login")
                        .header("Origin", "http://127.0.0.1:5173")
                        .header("Access-Control-Request-Method", "POST"))
                .andReturn();
        assertTrue("http://127.0.0.1:5173"
                .equals(allowed.getResponse().getHeader("Access-Control-Allow-Origin")));

        MvcResult denied = mvc.perform(options("/api/auth/login")
                        .header("Origin", "https://evil.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andReturn();
        assertTrue(denied.getResponse().getHeader("Access-Control-Allow-Origin") == null);
    }

    private String login(String account, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(java.util.Map.of(
                "studentNo", account, "password", password));
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        return node.path("data").path("token").asText();
    }
}

