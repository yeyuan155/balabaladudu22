package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.common.BizException;
import com.tablehub.config.AuthFilter;
import com.tablehub.config.AppProperties;
import com.tablehub.domain.AppUser;
import com.tablehub.service.HeaderFixService;
import com.tablehub.service.MaintenanceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运维接口（仅超级管理员）：
 * - 表头重算：按新的表头识别规则重算已入库工作表的列名
 * - 清理检索日志：按保留天数删历史日志
 * - 清理孤儿文件：删掉数据库里已无引用的落盘文件
 */
@RestController
public class AdminMaintenanceController {

    private final HeaderFixService headerFixService;
    private final MaintenanceService maintenanceService;
    private final AppProperties props;

    public AdminMaintenanceController(HeaderFixService headerFixService,
                                      MaintenanceService maintenanceService,
                                      AppProperties props) {
        this.headerFixService = headerFixService;
        this.maintenanceService = maintenanceService;
        this.props = props;
    }

    @PostMapping("/api/admin/maintenance/reheader")
    public ApiResponse<HeaderFixService.Result> reheader(HttpServletRequest request) {
        requireSuper(request);
        return ApiResponse.ok(headerFixService.reheaderAll());
    }

    @PostMapping("/api/admin/maintenance/purge-logs")
    public ApiResponse<Integer> purgeLogs(HttpServletRequest request,
                                          @RequestParam(value = "days", required = false) Integer days) {
        requireSuper(request);
        int keep = days == null ? props.getSearchLogKeepDays() : days;
        return ApiResponse.ok(maintenanceService.purgeSearchLogs(keep));
    }

    /** dryRun 默认 true：先看能清出多少，再决定要不要真删 */
    @PostMapping("/api/admin/maintenance/cleanup-files")
    public ApiResponse<MaintenanceService.CleanupResult> cleanupFiles(
            HttpServletRequest request,
            @RequestParam(value = "dryRun", defaultValue = "true") boolean dryRun) {
        requireSuper(request);
        return ApiResponse.ok(maintenanceService.cleanOrphanFiles(dryRun));
    }

    private void requireSuper(HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        if (current == null || !current.isSuper()) {
            throw new BizException(403, "只有超级管理员可以执行运维操作");
        }
    }
}
