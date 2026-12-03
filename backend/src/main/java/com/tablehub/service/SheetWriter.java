package com.tablehub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tablehub.config.AppProperties;
import com.tablehub.domain.ColumnMeta;
import com.tablehub.domain.SheetInfo;
import com.tablehub.parse.ParsedSheet;
import com.tablehub.parse.RowLine;
import com.tablehub.repo.ColumnRepository;
import com.tablehub.repo.RowRepository;
import com.tablehub.repo.SheetRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * 把解析结果落库：一个 ParsedSheet -> 一条 t_sheet + N 条 t_column + M 条 t_table_row。
 * 行数据走 JDBC 批量插入，避免 JPA 单条 insert 在大表上过慢。
 */
@Service
public class SheetWriter {

    private static final String INSERT_ROW =
            "INSERT INTO t_table_row (sheet_id, row_no, row_text, row_text_lc, cells_json, is_header) VALUES (?,?,?,?,?,?)";
    private static final int BATCH_SIZE = 500;

    private final SheetRepository sheetRepository;
    private final ColumnRepository columnRepository;
    private final RowRepository rowRepository;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AppProperties props;

    public SheetWriter(SheetRepository sheetRepository,
                       ColumnRepository columnRepository,
                       RowRepository rowRepository,
                       JdbcTemplate jdbcTemplate,
                       ObjectMapper objectMapper,
                       AppProperties props) {
        this.sheetRepository = sheetRepository;
        this.columnRepository = columnRepository;
        this.rowRepository = rowRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.props = props;
    }

    public record Summary(int sheetCount, int rowCount) {
    }

    @Transactional
    public Summary write(Long assetId, List<ParsedSheet> sheets) {
        int rowTotal = 0;
        for (int i = 0; i < sheets.size(); i++) {
            ParsedSheet parsed = sheets.get(i);
            SheetInfo sheet = new SheetInfo();
            sheet.setAssetId(assetId);
            sheet.setSheetIndex(i);
            sheet.setSheetName(parsed.name());
            sheet.setHeaderRowNo(parsed.hasHeader() ? parsed.headerRowNo() : null);
            sheet.setRowCount(parsed.rows().size());
            sheet.setColCount(parsed.columns().size());
            sheet.setConfidence(parsed.confidence());
            sheetRepository.saveAndFlush(sheet);

            List<ColumnMeta> columns = new ArrayList<>(parsed.columns().size());
            for (int c = 0; c < parsed.columns().size(); c++) {
                ColumnMeta column = new ColumnMeta();
                column.setSheetId(sheet.getId());
                column.setColIndex(c);
                column.setColName(parsed.columns().get(c));
                columns.add(column);
            }
            columnRepository.saveAll(columns);

            rowTotal += insertRows(sheet.getId(), parsed);
        }
        return new Summary(sheets.size(), rowTotal);
    }

    private int insertRows(Long sheetId, ParsedSheet parsed) {
        int limit = Math.max(1, props.getMaxRowsPerSheet());
        List<Object[]> batch = new ArrayList<>();
        int written = 0;
        for (RowLine row : parsed.rows()) {
            if (written >= limit) {
                break;
            }
            // row_text / row_text_lc 是 VARCHAR(4000)：超长行截断，保证插入不报错；
            // 完整内容仍在 cells_json 里，检索只是不用它做过滤。
            String text = clip(String.join(" ", row.cells()).trim());
            String json;
            try {
                json = objectMapper.writeValueAsString(row.cells());
            } catch (Exception e) {
                json = "[]";
            }
            boolean header = parsed.hasHeader() && row.rowNo() == parsed.headerRowNo();
            batch.add(new Object[]{sheetId, row.rowNo(), text, text.toLowerCase(Locale.ROOT), json, header ? 1 : 0});
            written++;
            if (batch.size() >= BATCH_SIZE) {
                jdbcTemplate.batchUpdate(INSERT_ROW, batch);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            jdbcTemplate.batchUpdate(INSERT_ROW, batch);
        }
        return written;
    }

    /** 单行列宽上限，与 t_table_row.row_text 的 VARCHAR(4000) 对齐 */
    private static final int ROW_TEXT_LIMIT = 4000;

    private String clip(String text) {
        return text.length() <= ROW_TEXT_LIMIT ? text : text.substring(0, ROW_TEXT_LIMIT);
    }

    /** 重新解析前清空旧数据，保证幂等。 */
    @Transactional
    public void clearChildren(Collection<Long> sheetIds) {
        if (sheetIds == null || sheetIds.isEmpty()) {
            return;
        }
        rowRepository.deleteBySheetIds(sheetIds);
        columnRepository.deleteBySheetIdIn(sheetIds);
        // 学科授权是工作表主键的从表，工作表删了关联必须一起删，否则会留下悬空行
        for (Long sheetId : sheetIds) {
            jdbcTemplate.update("DELETE FROM t_sheet_subject WHERE sheet_id = ?", sheetId);
        }
        for (Long sheetId : sheetIds) {
            sheetRepository.deleteById(sheetId);
        }
    }
}
