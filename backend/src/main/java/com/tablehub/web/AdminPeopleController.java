package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.config.AuthFilter;
import com.tablehub.domain.AppUser;
import com.tablehub.service.PeopleService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 合并后的人员视图：信息库登记 + 使用者账号是同一个人的两半。
 * 旧的 /api/admin/roster、/api/admin/users 保留不动，供回归脚本使用。
 */
@RestController
@RequestMapping("/api/admin/people")
public class AdminPeopleController {

    private final PeopleService peopleService;

    public AdminPeopleController(PeopleService peopleService) {
        this.peopleService = peopleService;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) String role,
                                                 @RequestParam(required = false) String subject,
                                                 @RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(peopleService.list(keyword, role, subject, page, size));
    }

    @DeleteMapping("/{key}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable String key, HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        peopleService.delete(key, current);
        return ApiResponse.ok(Map.of("message", "已删除「" + key + "」的信息库登记与账号"));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        return ApiResponse.ok(peopleService.create(str(body.get("name")), str(body.get("studentNo")),
                str(body.get("org")), str(body.get("subjects")), str(body.get("role")),
                str(body.get("password")), current));
    }

    @PutMapping("/{key}")
    public ApiResponse<Map<String, Object>> update(@PathVariable String key, @RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        return ApiResponse.ok(peopleService.update(key, str(body.get("name")), str(body.get("org")),
                str(body.get("subjects")), current));
    }

    @PostMapping("/batch")
    public ApiResponse<Map<String, Object>> batch(@RequestBody Map<String, Object> body,
                                                  HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        return ApiResponse.ok(peopleService.batch(str(body.get("action")), keys(body.get("keys")), current));
    }

    @PostMapping("/{key}/role")
    public ApiResponse<Map<String, Object>> role(@PathVariable String key, @RequestBody Map<String, Object> body,
                                                 HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        peopleService.changeRole(key, str(body.get("role")), current);
        return ApiResponse.ok(Map.of("message", "角色已更新"));
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static List<String> keys(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
        }
        return out;
    }
}
