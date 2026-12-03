package com.tablehub.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 只允许本机访问。
 *
 * 这个系统给学生的登录是"学号免密"，学号本身是半公开信息：只要请求能到达 8080，
 * 同网段任何人拿一个已登记的学号就能读到该学生被授权的全部答案。
 * 所以默认拒绝一切非环回地址的请求（app.access.local-only=true），
 * 与 server.address 绑定 127.0.0.1 形成两道防线：即使有人改了绑定或加了端口映射，这里仍然拦住。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalOnlyFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(LocalOnlyFilter.class);

    @Value("${app.access.local-only:true}")
    private boolean localOnly;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!localOnly) {
            chain.doFilter(request, response);
            return;
        }
        HttpServletRequest req = (HttpServletRequest) request;
        String remote = req.getRemoteAddr();
        if (isLoopback(remote)) {
            chain.doFilter(request, response);
            return;
        }
        String path = req.getRequestURI();
        log.warn("拒绝非本机访问：{} {} 来自 {}", req.getMethod(), path, remote);
        HttpServletResponse resp = (HttpServletResponse) response;
        resp.setStatus(HttpServletResponse.SC_FORBIDDEN);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resp.setContentType("application/json;charset=UTF-8");
        resp.getWriter().write("{\"code\":403,\"message\":\"本系统仅允许在本机访问\"}");
    }

    private boolean isLoopback(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        String value = ip.trim();
        if (value.startsWith("::ffff:")) {
            value = value.substring(7);
        }
        return "127.0.0.1".equals(value)
                || "::1".equals(value)
                || "0:0:0:0:0:0:0:1".equals(value)
                || value.startsWith("127.");
    }
}
