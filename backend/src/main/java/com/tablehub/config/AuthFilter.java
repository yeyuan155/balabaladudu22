package com.tablehub.config;

import com.tablehub.common.ApiResponse;
import com.tablehub.domain.AppUser;
import com.tablehub.service.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 登录态与角色校验：
 * - /api/auth/login、/api/health 公开；
 * - /api/admin/**、/api/tables/**、/api/stats 只给管理者；
 * - 使用者只能用模板检索（/api/search/template），其它检索口子一律 403。
 */
@Component
@Order(1)
public class AuthFilter extends OncePerRequestFilter {

    public static final String ATTR_USER = "authUser";

    private final AuthService authService;
    private final ObjectMapper objectMapper;

    public AuthFilter(AuthService authService, ObjectMapper objectMapper) {
        this.authService = authService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (!uri.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }
        if ("OPTIONS".equalsIgnoreCase(request.getMethod()) || isPublic(uri)) {
            chain.doFilter(request, response);
            return;
        }

        AppUser user = authService.resolveToken(request.getHeader("Authorization")).orElse(null);
        if (user == null) {
            write(response, 401, "请先登录（登录状态可能已过期）");
            return;
        }
        request.setAttribute(ATTR_USER, user);

        if (uri.startsWith("/api/admin/") && !user.isAdmin()) {
            write(response, 403, "只有管理者可以访问该功能");
            return;
        }
        if ((uri.startsWith("/api/tables") || uri.equals("/api/stats")) && !user.isAdmin()) {
            write(response, 403, "使用者不能浏览表格库，请在「检索」或「模板检索」里查询所选科目的答案");
            return;
        }
        // 使用者可用：模板检索、命中区间的整张小表、普通关键词检索（服务端按科目范围收口）
        // /api/search/open 会在服务器上拉起 WPS/Excel，只留给管理者，学生端不再放行
        if (!user.isAdmin() && uri.startsWith("/api/search/")
                && (uri.equals("/api/search/template") || uri.equals("/api/search/template/answers")
                    || uri.equals("/api/search/block") || uri.equals("/api/search/multi"))) {
            chain.doFilter(request, response);
            return;
        }
        if (!user.isAdmin() && uri.startsWith("/api/search/") && !uri.equals("/api/search")) {
            write(response, 403, "使用者可以使用「检索」与「模板检索」；批量检索与“用本机程序打开”仅管理者可用");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isPublic(String uri) {
        return uri.equals("/api/health") || uri.equals("/api/auth/login") || uri.equals("/api/auth/captcha")
                || uri.equals("/api/auth/mode") || uri.equals("/api/auth/activate");
    }

    private void write(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        objectMapper.writeValue(response.getWriter(), ApiResponse.fail(status, message));
    }
}
