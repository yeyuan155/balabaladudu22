package com.tablehub.service;

import com.tablehub.common.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginThrottleTest {

    @Test
    void 同一IP连续四十次登录尝试后开始拦截() {
        LoginThrottle throttle = new LoginThrottle();
        for (int i = 0; i < 39; i++) {
            throttle.recordAttempt("10.0.0.8");
            final String account = "2026000" + (i % 3);
            assertDoesNotThrow(() -> throttle.preCheck("10.0.0.8", account));
        }
        throttle.recordAttempt("10.0.0.8");
        // 第 40 次起拦截：学号是半公开信息，不限次数就能被逐个枚举
        BizException e = assertThrows(BizException.class, () -> throttle.preCheck("10.0.0.8", "20260099"));
        assertEquals(429, e.getCode());
        // 别的 IP 不受影响
        assertDoesNotThrow(() -> throttle.preCheck("10.0.0.9", "20260099"));
    }

    @Test
    void 同账号失败三次后要求验证码_八次后短暂锁定() {
        LoginThrottle throttle = new LoginThrottle();
        String ip = "10.0.0.2";
        String account = "demo-admin";
        for (int i = 0; i < 3; i++) {
            throttle.recordFailure(ip, account);
        }
        assertTrue(throttle.captchaRequired(ip, account));
        for (int i = 0; i < 5; i++) {
            throttle.recordFailure(ip, account);
        }
        BizException e = assertThrows(BizException.class, () -> throttle.preCheck(ip, account));
        assertEquals(429, e.getCode());
    }

    @Test
    void 登录成功会清掉该账号的失败计数() {
        LoginThrottle throttle = new LoginThrottle();
        throttle.recordFailure("10.0.0.3", "demo-admin2");
        throttle.recordSuccess("demo-admin2");
        assertTrue(!throttle.captchaRequired("10.0.0.4", "demo-admin2"));
    }
}
