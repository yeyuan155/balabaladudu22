package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.common.BizException;
import com.tablehub.domain.SubjectItem;
import com.tablehub.service.SubjectService;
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

/** 管理者专用：科目库的增删改查 + 一键上传 */
@RestController
@RequestMapping("/api/admin/subjects")
public class AdminSubjectController {

    private final SubjectService subjectService;

    public AdminSubjectController(SubjectService subjectService) {
        this.subjectService = subjectService;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "20") int size,
                                                 @RequestParam(required = false) String keyword) {
        Page<SubjectItem> result = subjectService.list(page, size, keyword);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("total", result.getTotalElements());
        view.put("page", page);
        view.put("size", size);
        view.put("rows", result.getContent());
        return ApiResponse.ok(view);
    }

    @PostMapping
    public ApiResponse<SubjectItem> create(@RequestBody Map<String, Object> body) {
        return ApiResponse.ok(subjectService.create(str(body.get("name")), str(body.get("remark")),
                bool(body.get("enabled"))));
    }

    @PutMapping("/{id}")
    public ApiResponse<SubjectItem> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(subjectService.update(id, str(body.get("name")), str(body.get("remark")),
                bool(body.get("enabled"))));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> delete(@PathVariable Long id) {
        subjectService.delete(id);
        return ApiResponse.ok("已删除");
    }

    @PostMapping("/import")
    public ApiResponse<SubjectService.ImportResult> importFile(@RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new BizException(400, "请选择科目库文件（xlsx / xls）");
        }
        return ApiResponse.ok(subjectService.importWorkbook(file.getOriginalFilename(), file.getBytes()));
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template() {
        byte[] bytes = subjectService.template();
        String name = "科目库导入模板.xlsx";
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .contentLength(bytes.length)
                .body(bytes);
    }

    private String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Boolean bool(Object value) {
        return value == null ? Boolean.TRUE : Boolean.valueOf(String.valueOf(value));
    }
}
