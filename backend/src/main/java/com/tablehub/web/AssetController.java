package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.dto.AssetDetail;
import com.tablehub.dto.AssetPage;
import com.tablehub.dto.RowPage;
import com.tablehub.dto.UploadBatchResult;
import com.tablehub.dto.UploadResult;
import com.tablehub.service.ImportService;
import com.tablehub.service.ImportJobService;
import com.tablehub.service.SheetExportService;
import com.tablehub.service.SheetSubjectService;
import com.tablehub.service.SystemOpenService;
import com.tablehub.service.TableQueryService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/tables")
public class AssetController {

    private final ImportService importService;
    private final ImportJobService importJobService;
    private final TableQueryService tableQueryService;
    private final SheetExportService sheetExportService;
    private final SystemOpenService systemOpenService;
    private final SheetSubjectService sheetSubjectService;

    public AssetController(ImportService importService, ImportJobService importJobService,
                           TableQueryService tableQueryService,
                           SheetExportService sheetExportService, SystemOpenService systemOpenService,
                           SheetSubjectService sheetSubjectService) {
        this.importService = importService;
        this.importJobService = importJobService;
        this.tableQueryService = tableQueryService;
        this.sheetExportService = sheetExportService;
        this.systemOpenService = systemOpenService;
        this.sheetSubjectService = sheetSubjectService;
    }

    /**
     * 上传 + 解析 + 入库，一次调用完成，支持一次选多个文件：
     * 表单里按同名参数 files 提交多个 part 即可；老的单文件参数 file 仍然兼容。
     */
    @PostMapping("/upload")
    public ApiResponse<UploadBatchResult> upload(@RequestParam(value = "files", required = false) List<MultipartFile> files,
                                                 @RequestParam(value = "file", required = false) MultipartFile file,
                                                 @RequestParam(value = "tags", required = false) String tags,
                                                 @RequestParam(value = "uploader", required = false) String uploader) {
        List<MultipartFile> all = new java.util.ArrayList<>();
        if (files != null) {
            all.addAll(files);
        }
        if (file != null) {
            all.add(file);
        }
        return ApiResponse.ok(importService.importFiles(all, tags, uploader));
    }

    /**
     * 异步上传：立刻返回 jobId，解析在后台排队跑，前端轮询 /upload/jobs/{jobId} 看进度。
     * 这是管理界面用的主入口；同步的 /upload 保留给脚本和排障用。
     */
    @PostMapping("/upload/async")
    public ApiResponse<ImportJobService.JobView> uploadAsync(
            @RequestParam(value = "files", required = false) List<MultipartFile> files,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "tags", required = false) String tags,
            @RequestParam(value = "uploader", required = false) String uploader) {
        List<MultipartFile> all = new java.util.ArrayList<>();
        if (files != null) {
            all.addAll(files);
        }
        if (file != null) {
            all.add(file);
        }
        return ApiResponse.ok(importJobService.submit(all, tags, uploader));
    }

    @GetMapping("/upload/jobs/{jobId}")
    public ApiResponse<ImportJobService.JobView> uploadJob(@PathVariable String jobId) {
        return ApiResponse.ok(importJobService.get(jobId));
    }

    @GetMapping
    public ApiResponse<AssetPage> list(@RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(tableQueryService.list(keyword, status, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<AssetDetail> detail(@PathVariable Long id) {
        return ApiResponse.ok(tableQueryService.detail(id));
    }

    /** 这张表每张工作表授权的学科（科目库 ID + 名称），管理者界面用来核对/改授权 */
    @GetMapping("/{id}/sheet-subjects")
    public ApiResponse<List<SheetSubjectService.SheetSubjects>> sheetSubjects(@PathVariable Long id) {
        return ApiResponse.ok(sheetSubjectService.ofAsset(id));
    }

    /** 改某张工作表的授权学科；body {subjectIds:[1,2]}，传空数组 = 收回该表所有使用者权限 */
    @org.springframework.web.bind.annotation.PutMapping("/{id}/sheets/{sheetId}/subjects")
    public ApiResponse<SheetSubjectService.SheetSubjects> setSheetSubjects(@PathVariable Long id,
                                                                          @PathVariable Long sheetId,
                                                                          @org.springframework.web.bind.annotation.RequestBody java.util.Map<String, Object> body) {
        Long owner = sheetSubjectService.assetIdOfSheet(sheetId);
        if (owner == null || !owner.equals(id)) {
            throw new com.tablehub.common.BizException(404, "这张工作表不属于该文件");
        }
        List<Long> ids = new java.util.ArrayList<>();
        Object raw = body.get("subjectIds");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                try {
                    ids.add(Long.parseLong(String.valueOf(item).trim()));
                } catch (NumberFormatException e) {
                    throw new com.tablehub.common.BizException(400, "subjectIds 只能是数字");
                }
            }
        }
        sheetSubjectService.replaceSheetSubjects(sheetId, ids);
        return ApiResponse.ok(new SheetSubjectService.SheetSubjects(sheetId, null,
                new java.util.ArrayList<>(sheetSubjectService.subjectIdsOfSheet(sheetId)),
                sheetSubjectService.namesOf(sheetSubjectService.subjectIdsOfSheet(sheetId))));
    }

    @GetMapping("/{id}/sheets/{sheetId}/rows")
    public ApiResponse<RowPage> rows(@PathVariable Long id,
                                     @PathVariable Long sheetId,
                                     @RequestParam(defaultValue = "1") int page,
                                     @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(tableQueryService.rows(sheetId, page, size));
    }

    /** 打开表并定位到指定行：返回该行所在的那一页。 */
    @GetMapping("/{id}/sheets/{sheetId}/locate")
    public ApiResponse<RowPage> locate(@PathVariable Long id,
                                       @PathVariable Long sheetId,
                                       @RequestParam("rowNo") int rowNo,
                                       @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(tableQueryService.locate(sheetId, rowNo, size));
    }

    /** 只导出命中的那张工作表：一个 xlsx 里有多张表时，不会把其他表带上。 */
    @GetMapping("/{id}/sheets/{sheetId}/export")
    public ResponseEntity<byte[]> exportSheet(@PathVariable Long id,
                                              @PathVariable Long sheetId,
                                              @RequestParam(required = false) Long highlightRowId) throws IOException {
        byte[] bytes = sheetExportService.exportSheet(id, sheetId, highlightRowId);
        String name = sheetExportService.suggestFileName(id, sheetId);
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .contentLength(bytes.length)
                .body(bytes);
    }

    /**
     * 用本机程序（WPS/Excel）打开命中的工作表：复制原文件保留排版，只给命中的单元格加黄底，
     * 打开后停在命中的那张表并把光标放到目标行。
     *
     * @param rows     命中行号，逗号分隔（兜底用）
     * @param cells    精确坐标 "45:1,2,4;47:1"（行号 1 基、列号 0 基），优先使用
     * @param keywords 关键词，`|` 分隔；范围内的单元格文本命中就涂黄（这是主力手段）
     * @param focusRow 打开后光标落到的行（点击小表时传小表首行）
     * @param fromRow  高亮范围起始行（小表区间，不传则全表）
     * @param toRow    高亮范围结束行
     */
    @PostMapping("/{id}/sheets/{sheetId}/open")
    public ApiResponse<SystemOpenService.OpenResult> openWithSystem(@PathVariable Long id,
                                                                    @PathVariable Long sheetId,
                                                                    @RequestParam(required = false) String rows,
                                                                    @RequestParam(required = false) String cells,
                                                                    @RequestParam(required = false) String keywords,
                                                                    @RequestParam(required = false) Integer focusRow,
                                                                    @RequestParam(required = false) Integer fromRow,
                                                                    @RequestParam(required = false) Integer toRow) {
        return ApiResponse.ok(systemOpenService.openHighlighted(id, sheetId, parseRowNos(rows), cells,
                parseKeywords(keywords), focusRow, fromRow, toRow));
    }

    private java.util.List<String> parseKeywords(String keywords) {
        java.util.List<String> list = new java.util.ArrayList<>();
        if (keywords == null || keywords.isBlank()) {
            return list;
        }
        for (String part : keywords.split("[|｜\\n]+")) {
            if (!part.isBlank()) {
                list.add(part.trim());
            }
        }
        return list;
    }

    private java.util.List<Integer> parseRowNos(String rows) {
        java.util.List<Integer> list = new java.util.ArrayList<>();
        if (rows == null || rows.isBlank()) {
            return list;
        }
        for (String part : rows.split("[,，;；\\s]+")) {
            if (part.isBlank()) {
                continue;
            }
            try {
                list.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // 非数字直接跳过
            }
        }
        return list;
    }

    @PostMapping("/{id}/reparse")
    public ApiResponse<UploadResult> reparse(@PathVariable Long id) {
        return ApiResponse.ok(importService.reparse(id));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        tableQueryService.delete(id);
        return ApiResponse.ok();
    }
}
