package com.tablehub.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tablehub.common.BizException;
import com.tablehub.domain.ColumnMeta;
import com.tablehub.domain.SheetInfo;
import com.tablehub.domain.TableAsset;
import com.tablehub.domain.TableRow;
import com.tablehub.repo.AssetRepository;
import com.tablehub.repo.ColumnRepository;
import com.tablehub.repo.RowRepository;
import com.tablehub.repo.SheetRepository;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 导出命中的那张工作表：一个 xlsx 里有多张表时，只导命中行所在的那张，
 * 命中行在导出文件里标黄，方便直接交出去。
 */
@Service
public class SheetExportService {

    private static final int MAX_ROWS = 50000;
    private static final int MAX_WIDTH = 40;

    private final AssetRepository assetRepository;
    private final SheetRepository sheetRepository;
    private final ColumnRepository columnRepository;
    private final RowRepository rowRepository;
    private final ObjectMapper objectMapper;

    public SheetExportService(AssetRepository assetRepository,
                              SheetRepository sheetRepository,
                              ColumnRepository columnRepository,
                              RowRepository rowRepository,
                              ObjectMapper objectMapper) {
        this.assetRepository = assetRepository;
        this.sheetRepository = sheetRepository;
        this.columnRepository = columnRepository;
        this.rowRepository = rowRepository;
        this.objectMapper = objectMapper;
    }

    public byte[] exportSheet(Long assetId, Long sheetId, Long highlightRowId) throws IOException {
        SheetInfo sheet = sheetRepository.findById(sheetId)
                .orElseThrow(() -> new BizException(404, "工作表不存在：" + sheetId));
        if (!sheet.getAssetId().equals(assetId)) {
            throw new BizException(404, "工作表不属于该文件");
        }
        TableAsset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new BizException(404, "文件不存在：" + assetId));
        List<TableRow> rows = rowRepository.findBySheetIdOrderByRowNoAsc(sheetId);
        if (rows.size() > MAX_ROWS) {
            throw new BizException(400, "该表 " + rows.size() + " 行，超过单次导出上限 " + MAX_ROWS + " 行");
        }
        List<String> columns = new ArrayList<>();
        for (ColumnMeta column : columnRepository.findBySheetIdOrderByColIndexAsc(sheetId)) {
            columns.add(column.getColName());
        }

        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet target = wb.createSheet(safeSheetName(sheet.getSheetName()));
            CellStyle headStyle = headStyle(wb);
            CellStyle hitStyle = hitStyle(wb);

            int r = 0;
            if (!columns.isEmpty()) {
                Row head = target.createRow(r++);
                for (int i = 0; i < columns.size(); i++) {
                    Cell cell = head.createCell(i);
                    cell.setCellValue(columns.get(i));
                    cell.setCellStyle(headStyle);
                }
            }
            for (TableRow row : rows) {
                List<String> cells = parseCells(row.getCellsJson());
                Row line = target.createRow(r++);
                for (int i = 0; i < cells.size(); i++) {
                    Cell cell = line.createCell(i);
                    cell.setCellValue(cells.get(i));
                    if (highlightRowId != null && highlightRowId.equals(row.getId())) {
                        cell.setCellStyle(hitStyle);
                    }
                }
            }
            int width = Math.min(Math.max(columns.size(), 4), MAX_WIDTH);
            for (int i = 0; i < width; i++) {
                target.setColumnWidth(i, 18 * 256);
            }
            if (r > 0) {
                target.createFreezePane(0, columns.isEmpty() ? 0 : 1);
            }
            target.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(0, Math.max(0, r - 1), 0,
                    Math.max(0, Math.min(columns.size(), MAX_WIDTH) - 1)));

            wb.write(out);
            return out.toByteArray();
        }
    }

    public String suggestFileName(Long assetId, Long sheetId) {
        String assetName = assetRepository.findById(assetId).map(TableAsset::getName).orElse("表格");
        String sheetName = sheetRepository.findById(sheetId).map(SheetInfo::getSheetName).orElse("");
        String base = assetName.contains(".") ? assetName.substring(0, assetName.lastIndexOf('.')) : assetName;
        return base + (sheetName.isBlank() ? "" : "_" + sheetName) + ".xlsx";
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

    private String safeSheetName(String name) {
        String value = name == null || name.isBlank() ? "Sheet1" : name;
        value = value.replaceAll("[\\\\/:*?\\[\\]]", "_");
        return value.length() > 31 ? value.substring(0, 31) : value;
    }

    private CellStyle headStyle(Workbook wb) {
        CellStyle style = wb.createCellStyle();
        Font font = wb.createFont();
        font.setBold(true);
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        return style;
    }

    private CellStyle hitStyle(Workbook wb) {
        CellStyle style = wb.createCellStyle();
        style.setFillForegroundColor(IndexedColors.YELLOW.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        return style;
    }
}
