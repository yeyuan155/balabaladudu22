package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.common.BizException;
import com.tablehub.config.AuthFilter;
import com.tablehub.config.ClientIpResolver;
import com.tablehub.domain.AppUser;
import com.tablehub.dto.BatchSearchResponse;
import com.tablehub.dto.MultiSearchResponse;
import com.tablehub.dto.RowPage;
import com.tablehub.dto.SearchResponse;
import com.tablehub.dto.SheetBlock;
import com.tablehub.dto.TemplateAnswerResponse;
import com.tablehub.dto.TemplateSearchResponse;
import com.tablehub.service.AuthService;
import com.tablehub.service.BatchSearchService;
import com.tablehub.service.SearchService;
import com.tablehub.service.SheetSubjectService;
import com.tablehub.service.SystemOpenService;
import com.tablehub.service.TableQueryService;
import com.tablehub.service.TemplateSearchService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api")
public class SearchController {

    private final SearchService searchService;
    private final BatchSearchService batchSearchService;
    private final TemplateSearchService templateSearchService;
    private final TableQueryService tableQueryService;
    private final AuthService authService;
    private final SystemOpenService systemOpenService;
    private final SheetSubjectService sheetSubjectService;
    private final ClientIpResolver clientIpResolver;

    public SearchController(SearchService searchService,
                            BatchSearchService batchSearchService,
                            TemplateSearchService templateSearchService,
                            TableQueryService tableQueryService,
                            AuthService authService,
                            SystemOpenService systemOpenService,
                            SheetSubjectService sheetSubjectService,
                            ClientIpResolver clientIpResolver) {
        this.searchService = searchService;
        this.batchSearchService = batchSearchService;
        this.templateSearchService = templateSearchService;
        this.tableQueryService = tableQueryService;
        this.authService = authService;
        this.systemOpenService = systemOpenService;
        this.sheetSubjectService = sheetSubjectService;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping("/search")
    public ApiResponse<SearchResponse> search(@RequestParam("q") String q,
                                              @RequestParam(required = false) Long assetId,
                                              @RequestParam(required = false) Long sheetId,
                                              @RequestParam(required = false) String tag,
                                              @RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "20") int size,
                                              HttpServletRequest request) {
        AppUser user = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        return ApiResponse.ok(searchService.searchScopedToSheets(q, assetId, sheetId, tag, page, size,
                clientIp(request), allowedSheets(user), allowedAssets(user)));
    }

    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> stats() {
        return ApiResponse.ok(tableQueryService.stats());
    }

    /** 一个搜索栏多个关键词：body {text:"a\nb"} 或 {queries:["a","b"]}。 */
    @PostMapping("/search/multi")
    @SuppressWarnings("unchecked")
    public ApiResponse<MultiSearchResponse> multiSearch(@RequestBody Map<String, Object> body,
                                                        HttpServletRequest request) {
        List<String> queries = new ArrayList<>();
        Object rawQueries = body.get("queries");
        if (rawQueries instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    queries.add(String.valueOf(item).trim());
                }
            }
        }
        if (queries.isEmpty()) {
            queries = searchService.splitQueries(body.get("text") == null ? null : String.valueOf(body.get("text")));
        } else if (queries.size() > 20) {
            throw new BizException(400, "一次最多 20 个关键词，请拆分后再查");
        }
        Long assetId = toLong(body.get("assetId"));
        String tag = body.get("tag") == null ? null : String.valueOf(body.get("tag"));
        int size = body.get("size") == null ? 5 : Math.min(Math.max(1, toInt(body.get("size"))), 20);
        AppUser user = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        return ApiResponse.ok(searchService.searchMultiScopedToSheets(queries, assetId, tag, size, clientIp(request),
                allowedSheets(user), allowedAssets(user)));
    }

    /**
     * 使用者能搜的资产范围：null = 不限（管理者）；没选科目时给空集合（什么都搜不到而不是全放开）。
     */
    private Set<Long> allowedAssets(AppUser user) {
        if (user == null || user.isAdmin()) {
            return null;
        }
        Set<Long> ids = authService.allowedAssetIds(user);
        return ids == null ? Set.of() : ids;
    }

    /** 使用者能搜的工作表范围：null = 不限（管理者）；没选科目时给空集合 */
    private Set<Long> allowedSheets(AppUser user) {
        if (user == null || user.isAdmin()) {
            return null;
        }
        Set<Long> ids = authService.allowedSheetIds(user);
        return ids == null ? Set.of() : ids;
    }

    /**
     * 工作表必须真的属于这个文件，且在使用者授权范围内。
     * 只校验 assetId 会被"借自己的 assetId + 别人的 sheetId"绕过，所以两张表的关系也要验。
     */
    private void requireSheetOwnedByAsset(AppUser user, Long assetId, Long sheetId) {
        if (!sheetSubjectService.assetExists(assetId)) {
            throw new BizException(404, "表格不存在：" + assetId);
        }
        Long owner = sheetSubjectService.assetIdOfSheet(sheetId);
        if (owner == null) {
            throw new BizException(404, "工作表不存在：" + sheetId);
        }
        if (!owner.equals(assetId)) {
            throw new BizException(403, "工作表不属于该文件，拒绝访问");
        }
        if (!authService.sheetAllowed(user, sheetId)) {
            throw new BizException(403, "这张工作表不在你的可查学科范围里");
        }
    }

    /** 模板检索：body {text:"正确完整的科目名称：xxx\n1题：yyy\n2题：zzz"}。 */
    @PostMapping("/search/template")
    public ApiResponse<TemplateSearchResponse> templateSearch(@RequestBody Map<String, Object> body,
                                                              HttpServletRequest request) {
        AppUser user = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        return ApiResponse.ok(templateSearchService.run(
                body.get("text") == null ? null : String.valueOf(body.get("text")), clientIp(request), user));
    }

    /**
     * 逐题匹配出答案：body {subject:"经济学基础", questions:["题干1","题干2"...]}
     * 每道题直接回一条答案 + 出处，内部复用模板检索的级联收窄。
     */
    @PostMapping("/search/template/answers")
    public ApiResponse<TemplateAnswerResponse> templateAnswers(@RequestBody Map<String, Object> body,
                                                                HttpServletRequest request) {
        AppUser user = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        String subject = body.get("subject") == null ? null : String.valueOf(body.get("subject"));
        List<String> questions = new ArrayList<>();
        Object raw = body.get("questions");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    questions.add(String.valueOf(item));
                }
            }
        } else if (raw != null) {
            questions.add(String.valueOf(raw));
        }
        return ApiResponse.ok(templateSearchService.answer(subject, questions, clientIp(request), user));
    }

    /**
     * 用本机 WPS/Excel 打开「只含这一张小表」的副本（使用者也能用）。
     * body {assetId, sheetId, fromRow?, toRow?, rowNo?, cells?, keywords?, focusRow?}
     * 没给 fromRow/toRow 就用 rowNo 找它落在哪张小表；给了区间就必须正好是一张小表。
     * 生成的是新工作簿，只搬这一张小表，同一张工作表里的其它卷子不会出现在里面。
     */
    @PostMapping("/search/open")
    public ApiResponse<SystemOpenService.OpenResult> openBlock(@RequestBody Map<String, Object> body,
                                                              HttpServletRequest request) {
        AppUser user = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        Long assetId = parseLong(body.get("assetId"), "assetId");
        Long sheetId = parseLong(body.get("sheetId"), "sheetId");
        requireSheetOwnedByAsset(user, assetId, sheetId);
        Integer fromRow = body.get("fromRow") == null ? null : parseLong(body.get("fromRow"), "fromRow").intValue();
        Integer toRow = body.get("toRow") == null ? null : parseLong(body.get("toRow"), "toRow").intValue();
        if (fromRow == null || toRow == null) {
            Integer rowNo = body.get("rowNo") == null ? null : parseLong(body.get("rowNo"), "rowNo").intValue();
            SheetBlock block = rowNo == null ? null : templateSearchService.blockContaining(sheetId, rowNo);
            if (block == null) {
                throw new BizException(400, "没有找到这一行所在的小表，无法只打开小表");
            }
            fromRow = block.startRowNo();
            toRow = block.endRowNo();
        } else {
            SheetBlock block = templateSearchService.blockAt(sheetId, fromRow, toRow);
            if (block == null) {
                throw new BizException(403, "只能按小表整张打开（第 " + fromRow + "–" + toRow + " 行不是一个完整的小表）");
            }
        }
        Integer focusRow = body.get("focusRow") == null ? null : parseLong(body.get("focusRow"), "focusRow").intValue();
        String cells = body.get("cells") == null ? null : String.valueOf(body.get("cells"));
        List<String> keywords = new ArrayList<>();
        Object raw = body.get("keywords");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    keywords.add(String.valueOf(item).trim());
                }
            }
        } else if (raw != null && !String.valueOf(raw).isBlank()) {
            keywords.add(String.valueOf(raw).trim());
        }
        String label = body.get("label") == null ? null : String.valueOf(body.get("label"));
        return ApiResponse.ok(systemOpenService.openBlockOnly(assetId, sheetId, fromRow, toRow, label,
                cells, keywords, focusRow));
    }

    /**
     * 只取命中的那一张小表：使用者要按学科范围校验资产，管理者直接看。
     * body {assetId, sheetId, fromRow, toRow}
     */
    @PostMapping("/search/block")
    public ApiResponse<RowPage> block(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        AppUser user = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        Long assetId = parseLong(body.get("assetId"), "assetId");
        Long sheetId = parseLong(body.get("sheetId"), "sheetId");
        int fromRow = parseLong(body.get("fromRow"), "fromRow").intValue();
        int toRow = parseLong(body.get("toRow"), "toRow").intValue();
        requireSheetOwnedByAsset(user, assetId, sheetId);
        if (user != null && !user.isAdmin()) {
            SheetBlock block = templateSearchService.blockAt(sheetId, fromRow, toRow);
            if (block == null) {
                throw new BizException(403, "只能按小表整张查看（第 " + fromRow + "–" + toRow + " 行不是一个完整的小表）");
            }
        }
        return ApiResponse.ok(tableQueryService.range(sheetId, fromRow, toRow));
    }

    private Long parseLong(Object value, String name) {
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (Exception e) {
            throw new BizException(400, "参数 " + name + " 需要是数字");
        }
    }

    /** 批量检索：上传关键词清单，逐条检索，返回每个关键词命中的表/行/列。 */
    @PostMapping("/search/batch")
    public ApiResponse<BatchSearchResponse> batchSearch(@RequestParam("file") MultipartFile file,
                                                        @RequestParam(required = false) Long assetId,
                                                        @RequestParam(required = false) String tag,
                                                        @RequestParam(defaultValue = "5") int hitsPerKeyword,
                                                        HttpServletRequest request) throws IOException {
        checkFile(file);
        return ApiResponse.ok(batchSearchService.run(file.getOriginalFilename(), file.getBytes(), assetId, tag,
                hitsPerKeyword, clientIp(request)));
    }

    /** 同一份清单再跑一次并直接返回 xlsx，保证导出内容与页面结果一致。 */
    @PostMapping("/search/batch/export")
    public ResponseEntity<byte[]> batchExport(@RequestParam("file") MultipartFile file,
                                              @RequestParam(required = false) Long assetId,
                                              @RequestParam(required = false) String tag,
                                              @RequestParam(defaultValue = "5") int hitsPerKeyword,
                                              HttpServletRequest request) throws IOException {
        checkFile(file);
        BatchSearchResponse response = batchSearchService.run(file.getOriginalFilename(), file.getBytes(), assetId, tag,
                hitsPerKeyword, clientIp(request));
        byte[] bytes = batchSearchService.export(response);
        String name = "批量检索结果_" + System.currentTimeMillis() + ".xlsx";
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .contentLength(bytes.length)
                .body(bytes);
    }

    private void checkFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException(400, "请上传关键词清单文件（csv / txt / xlsx）");
        }
    }

    @GetMapping("/health")
    public ApiResponse<String> health() {
        return ApiResponse.ok("up");
    }

    private Long toLong(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private int toInt(Object value) {
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 5;
        }
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(request);
    }
}
