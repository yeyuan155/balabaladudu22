package com.tablehub.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientIpResolverTest {

    private MockHttpServletRequest request(String remoteAddr, String xff) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr(remoteAddr);
        if (xff != null) {
            req.addHeader("X-Forwarded-For", xff);
        }
        return req;
    }

    @Test
    void 没有配置受信代理时忽略伪造的转发头() {
        ClientIpResolver resolver = new ClientIpResolver("");
        // 攻击者自己写 X-Forwarded-For，不应影响限流用的来源 IP
        assertEquals("192.168.1.9", resolver.resolve(request("192.168.1.9", "1.2.3.4")));
        assertEquals("192.168.1.9", resolver.resolve(request("192.168.1.9", null)));
    }

    @Test
    void 来源是受信代理时才采信转发头并从右往左取第一个非受信地址() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.1,10.1.0.0/16");
        assertEquals("203.0.113.7",
                resolver.resolve(request("10.0.0.1", "203.0.113.7, 10.1.2.3")));
        // 整条链都是受信代理：退回代理自身的地址
        assertEquals("10.0.0.1", resolver.resolve(request("10.0.0.1", "10.1.2.3")));
        // IPv4 映射的 IPv6 形式应被归一
        assertEquals("203.0.113.7", resolver.resolve(request("::ffff:10.0.0.1", "203.0.113.7")));
    }
}
