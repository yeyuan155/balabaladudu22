package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.common.BizException;
import com.tablehub.domain.RosterEntry;
import com.tablehub.service.RosterService;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** 管理者专用：人员信息库的增删改查 + 一键上传 */
@RestController
@RequestMapping("/api/admin/roster")
public class AdminRosterController {

    private final RosterService rosterService;
    private final com.tablehub.service.AuthService authService;

    public AdminRosterController(RosterService rosterService, com.tablehub.service.AuthService authService) {
        this.rosterService = rosterService;
        this.authService = authService;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "20") int size,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) String subject) {
        Page<RosterEntry> result = rosterService.list(page, size, keyword, subject);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("total", result.getTotalElements());
        view.put("page", page);
        view.put("size", size);
        view.put("rows", result.getContent());
        return ApiResponse.ok(view);
    }

    /** 信息库里登记过的科目（去重），给「按科目筛选」下拉用 */
    @GetMapping("/subjects")
    public ApiResponse<Map<String, Object>> subjects() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("rows", rosterService.subjectsInUse());
        return ApiResponse.ok(view);
    }

    @PostMapping
    public ApiResponse<RosterEntry> create(@RequestBody Map<String, Object> body) {
        return ApiResponse.ok(rosterService.create(str(body.get("name")), studentNo(body),
                str(body.get("org")), str(body.get("subjects"))));
    }

    @PutMapping("/{id}")
    public ApiResponse<RosterEntry> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(rosterService.update(id, str(body.get("name")), studentNo(body),
                str(body.get("org")), str(body.get("subjects"))));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> delete(@PathVariable Long id) {
        rosterService.delete(id);
        return ApiResponse.ok("已删除");
    }

    /** 一键上传信息库：xlsx / xls，表头认「姓名 / 学号 / 所属机构 / 所选科目」 */
    @PostMapping("/import")
    public ApiResponse<RosterService.ImportResult> importFile(@RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new BizException(400, "请选择信息库文件（xlsx / xls）");
        }
        return ApiResponse.ok(rosterService.importWorkbook(file.getOriginalFilename(), file.getBytes()));
    }

    /** 下载导入模板（表头 + 一行示例） */
    @GetMapping("/template")
    public ResponseEntity<byte[]> template() {
        byte[] bytes = rosterService.template();
        String name = "人员信息库导入模板.xlsx";
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .contentLength(bytes.length)
                .body(bytes);
    }

    /**
     * 给学生发一个新的激活码（明文只在这里返回一次，库里只存哈希）。
     * 会清掉该学生旧密码，让他用新码重新设密码。
     */
    @PostMapping("/{id}/activation")
    public ApiResponse<com.tablehub.service.AuthService.ActivationCode> issueActivation(@PathVariable Long id) {
        return ApiResponse.ok(authService.issueActivation(id));
    }

    /** 给所有还没激活的学生批量生成激活码（一次最多 2000 个，避免误点生成一本书） */
    @PostMapping("/activation/batch")
    public ApiResponse<java.util.List<com.tablehub.service.AuthService.ActivationCode>> issueActivations() {
        return ApiResponse.ok(authService.issueActivationsForPending(2000));
    }

    private String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 学号字段：新前端传 studentNo，老前端传 phone，都按学号处理 */
    private String studentNo(Map<String, Object> body) {
        Object value = body.get("studentNo") != null ? body.get("studentNo") : body.get("phone");
        return str(value);
    }
}
