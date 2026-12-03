package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.config.AuthFilter;
import com.tablehub.domain.AppUser;
import com.tablehub.service.AnnouncementService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 登录公告：所有登录用户可读，只有超级管理员可写 */
@RestController
public class AnnouncementController {

    private final AnnouncementService announcementService;

    public AnnouncementController(AnnouncementService announcementService) {
        this.announcementService = announcementService;
    }

    @GetMapping("/api/announcement")
    public ApiResponse<Map<String, Object>> get() {
        return ApiResponse.ok(announcementService.get());
    }

    @PutMapping("/api/admin/announcement")
    public ApiResponse<Map<String, Object>> update(@RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        String content = body.get("content") == null ? "" : String.valueOf(body.get("content"));
        return ApiResponse.ok(announcementService.update(content, current));
    }
}
