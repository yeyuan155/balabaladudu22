package com.tablehub.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tablehub.domain.ColumnMeta;
import com.tablehub.domain.SheetInfo;
import com.tablehub.domain.TableAsset;
import com.tablehub.domain.TableRow;
import com.tablehub.parse.ParsedSheet;
import com.tablehub.parse.RowLine;
import com.tablehub.parse.SheetAssembler;
import com.tablehub.repo.AssetRepository;
import com.tablehub.repo.ColumnRepository;
import com.tablehub.repo.RowRepository;
import com.tablehub.repo.SheetRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 按新的表头识别规则，把已入库工作表的列名与表头行号就地重算一遍。
 *
 * <p>只改 t_sheet.header_row_no / t_sheet.col_count 与 t_column.col_name，
 * 不动行数据、不动工作表 ID，所以工作表学科授权不会丢。</p>
 */
@Service
public class HeaderFixService {

    private static final Logger log = LoggerFactory.getLogger(HeaderFixService.class);

    private final AssetRepository assetRepository;
    private final SheetRepository sheetRepository;
    private final ColumnRepository columnRepository;
    private final RowRepository rowRepository;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    public HeaderFixService(AssetRepository assetRepository, SheetRepository sheetRepository,
                            ColumnRepository columnRepository, RowRepository rowRepository,
                            ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.assetRepository = assetRepository;
        this.sheetRepository = sheetRepository;
        this.columnRepository = columnRepository;
        this.rowRepository = rowRepository;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Result reheaderAll() {
        int sheets = 0;
        int changed = 0;
        for (TableAsset asset : assetRepository.findAll()) {
            if (!"READY".equals(asset.getStatus())) {
                continue;
            }
            for (SheetInfo sheet : sheetRepository.findByAssetIdOrderBySheetIndexAsc(asset.getId())) {
                sheets++;
                if (reheader(sheet)) {
                    changed++;
                }
            }
        }
        log.info("表头重算完成：{} 张工作表，改动 {} 张", sheets, changed);
        return new Result(sheets, changed);
    }

    @Transactional
    public boolean reheader(SheetInfo sheet) {
        List<TableRow> rows = rowRepository.findBySheetIdOrderByRowNoAsc(sheet.getId());
        if (rows.isEmpty()) {
            return false;
        }
        List<RowLine> lines = new ArrayList<>(rows.size());
        for (TableRow row : rows) {
            lines.add(new RowLine(row.getRowNo() == null ? 0 : row.getRowNo(), parseCells(row.getCellsJson())));
        }
        ParsedSheet parsed = SheetAssembler.build(sheet.getSheetName(), lines, sheet.getConfidence() == null ? 1.0 : sheet.getConfidence());
        if (parsed.columns().isEmpty()) {
            return false;
        }

        List<ColumnMeta> existing = columnRepository.findBySheetIdOrderByColIndexAsc(sheet.getId());
        List<String> columns = parsed.columns();
        boolean changed = false;

        for (int c = 0; c < columns.size(); c++) {
            ColumnMeta column = c < existing.size() ? existing.get(c) : null;
            if (column == null) {
                ColumnMeta created = new ColumnMeta();
                created.setSheetId(sheet.getId());
                created.setColIndex(c);
                created.setColName(columns.get(c));
                columnRepository.save(created);
                changed = true;
                continue;
            }
            if (!columns.get(c).equals(column.getColName())) {
                column.setColName(columns.get(c));
                columnRepository.save(column);
                changed = true;
            }
        }

        Integer newHeader = parsed.hasHeader() ? parsed.headerRowNo() : null;
        if (newHeader != null && !newHeader.equals(sheet.getHeaderRowNo())) {
            sheet.setHeaderRowNo(newHeader);
            changed = true;
        }
        if (sheet.getColCount() == null || sheet.getColCount() != columns.size()) {
            sheet.setColCount(columns.size());
            changed = true;
        }
        if (changed) {
            sheetRepository.save(sheet);
            // 行内 header 标记同步：只有真正表头那一行标记为 1
            jdbcTemplate.update("UPDATE t_table_row SET is_header = 0 WHERE sheet_id = ?", sheet.getId());
            if (newHeader != null) {
                jdbcTemplate.update("UPDATE t_table_row SET is_header = 1 WHERE sheet_id = ? AND row_no = ?",
                        sheet.getId(), newHeader);
            }
        }
        return changed;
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

    public record Result(int sheets, int changed) {
    }
}
