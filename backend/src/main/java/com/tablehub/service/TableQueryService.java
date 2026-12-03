package com.tablehub.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tablehub.common.BizException;
import com.tablehub.domain.ColumnMeta;
import com.tablehub.domain.SheetInfo;
import com.tablehub.domain.TableAsset;
import com.tablehub.domain.TableRow;
import com.tablehub.dto.AssetDetail;
import com.tablehub.dto.AssetPage;
import com.tablehub.dto.AssetSummary;
import com.tablehub.dto.RowPage;
import com.tablehub.dto.RowView;
import com.tablehub.dto.SheetView;
import com.tablehub.repo.AssetRepository;
import com.tablehub.repo.ColumnRepository;
import com.tablehub.repo.RowRepository;
import com.tablehub.repo.SheetRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 表格库的查询/预览/删除。 */
@Service
public class TableQueryService {

    private final AssetRepository assetRepository;
    private final SheetRepository sheetRepository;
    private final ColumnRepository columnRepository;
    private final RowRepository rowRepository;
    private final SheetWriter sheetWriter;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final com.tablehub.storage.StorageService storageService;

    public TableQueryService(AssetRepository assetRepository,
                             SheetRepository sheetRepository,
                             ColumnRepository columnRepository,
                             RowRepository rowRepository,
                             SheetWriter sheetWriter,
                             ObjectMapper objectMapper,
                             JdbcTemplate jdbcTemplate,
                             com.tablehub.storage.StorageService storageService) {
        this.assetRepository = assetRepository;
        this.sheetRepository = sheetRepository;
        this.columnRepository = columnRepository;
        this.rowRepository = rowRepository;
        this.sheetWriter = sheetWriter;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
    }

    public AssetPage list(String keyword, String status, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 100);

        Specification<TableAsset> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (keyword != null && !keyword.isBlank()) {
                String kw = "%" + keyword.trim().toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("name")), kw),
                        cb.like(cb.lower(root.get("tags")), kw)
                ));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status.trim().toUpperCase()));
            }
            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(new Predicate[0]));
        };

        Page<TableAsset> result = assetRepository.findAll(spec,
                PageRequest.of(p - 1, s, Sort.by(Sort.Direction.DESC, "id")));
        return new AssetPage(result.getContent().stream().map(AssetSummary::of).toList(),
                result.getTotalElements(), p, s);
    }

    public AssetDetail detail(Long assetId) {
        TableAsset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new BizException(404, "表格不存在"));
        List<SheetView> sheets = sheetRepository.findByAssetIdOrderBySheetIndexAsc(assetId)
                .stream().map(SheetView::of).toList();
        return new AssetDetail(AssetSummary.of(asset), sheets);
    }

    public RowPage rows(Long sheetId, int page, int size) {
        SheetInfo sheet = sheetRepository.findById(sheetId)
                .orElseThrow(() -> new BizException(404, "工作表不存在"));
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 2000);

        List<String> columns = columnRepository.findBySheetIdOrderByColIndexAsc(sheetId)
                .stream().map(ColumnMeta::getColName).toList();

        Page<TableRow> rows = rowRepository.findBySheetIdOrderByRowNoAsc(sheetId, PageRequest.of(p - 1, s));
        List<RowView> views = rows.getContent().stream()
                .map(r -> new RowView(r.getRowNo() == null ? 0 : r.getRowNo(),
                        Boolean.TRUE.equals(r.getHeader()), parseCells(r.getCellsJson())))
                .toList();
        return new RowPage(views, columns, rows.getTotalElements(), p, s);
    }

    /** 打开表并定位：按行号算出所在页码，返回这一页的行（前端滚到高亮行）。 */
    public RowPage locate(Long sheetId, int rowNo, int size) {
        int s = Math.min(Math.max(1, size), 2000);
        long before = rowRepository.countBySheetIdAndRowNoLessThan(sheetId, Math.max(1, rowNo));
        int page = (int) (before / s) + 1;
        return rows(sheetId, page, s);
    }

    /**
     * 只取一小段行（小表区间）：使用者查询答案时，只把命中的那一张小表发给他，
     * 其它小表的内容不出后端。
     */
    public RowPage range(Long sheetId, int fromRow, int toRow) {
        SheetInfo sheet = sheetRepository.findById(sheetId)
                .orElseThrow(() -> new BizException(404, "工作表不存在"));
        int from = fromRow <= 0 ? 1 : fromRow;
        int to = toRow <= 0 ? Integer.MAX_VALUE : toRow;
        List<String> columns = columnRepository.findBySheetIdOrderByColIndexAsc(sheetId)
                .stream().map(ColumnMeta::getColName).toList();
        List<RowView> views = new ArrayList<>();
        for (TableRow row : rowRepository.findBySheetIdOrderByRowNoAsc(sheetId)) {
            int no = row.getRowNo() == null ? 0 : row.getRowNo();
            if (no >= from && no <= to) {
                views.add(new RowView(no, Boolean.TRUE.equals(row.getHeader()), parseCells(row.getCellsJson())));
            }
        }
        return new RowPage(views, columns, views.size(), 1, Math.max(1, views.size()));
    }

    @Transactional
    public void delete(Long assetId) {
        TableAsset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new BizException(404, "表格不存在"));
        String storagePath = asset.getStoragePath();
        List<Long> sheetIds = sheetRepository.findByAssetIdOrderBySheetIndexAsc(assetId)
                .stream().map(SheetInfo::getId).toList();
        // 同一份文件（sha256 相同）可能被多条资产记录共用：先数清楚有几条记录引用，再删记录
        // 注意必须先查后删：JPA 的 delete 在同事务里要 flush 之后才从库里消失，先删后查会数到自己
        Long sharing = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_table_asset WHERE storage_path = ?", Long.class, storagePath);
        sheetWriter.clearChildren(sheetIds);
        assetRepository.delete(asset);
        assetRepository.flush();
        if (sharing == null || sharing <= 1) {
            storageService.delete(storagePath);
        }
    }

    public Map<String, Object> stats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("assets", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_table_asset", Long.class));
        stats.put("readyAssets", jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_table_asset WHERE status = 'READY'", Long.class));
        stats.put("sheets", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_sheet", Long.class));
        stats.put("rows", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_table_row", Long.class));
        stats.put("searches", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_search_log", Long.class));
        return stats;
    }

    private List<String> parseCells(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of(json);
        }
    }
}

