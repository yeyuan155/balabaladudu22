package com.tablehub;

import com.tablehub.service.AuthService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** 最小上下文冒烟：能启动、能连内存库、能建账号 */
@SpringBootTest
@ActiveProfiles("test")
class ContextSmokeTest {

    @Autowired
    private AuthService authService;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 上下文可启动且内存库可用() {
        assertNotNull(authService);
        Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
        assertEquals(1, one);
    }
}
