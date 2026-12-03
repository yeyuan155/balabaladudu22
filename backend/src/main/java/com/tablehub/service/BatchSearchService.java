package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.dto.BatchKeywordResult;
import com.tablehub.dto.BatchSearchResponse;
import com.tablehub.dto.SearchHit;
import com.tablehub.dto.SearchResponse;
import com.tablehub.util.TextUtil;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 批量关键词检索：上传一份关键词清单（csv / txt / xlsx），逐条检索并汇总。
 * 导出 Excel 复用同一份结果，不重复查库（导出时按同样的入参再跑一次，保证与页面一致）。
 */
@Service
public class BatchSearchService {

    /** 一次批量最多 200 个关键词：再多就应该改成异步任务 + 进度条，而不是同步接口。 */
    private static final int MAX_KEYWORDS = 200;
    private static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    private static final Set<String> HEADER_WORDS = Set.of("关键词", "关键字", "keyword", "keywords", "关键词清单");

    private final SearchService searchService;

    public BatchSearchService(SearchService searchService) {
        this.searchService = searchService;
    }

    public BatchSearchResponse run(String fileName, byte[] bytes, Long assetId, String tag, int hitsPerKeyword, String ip) {
        long start = System.currentTimeMillis();
        List<String> keywords = readKeywords(fileName, bytes);
        int limit = Math.min(Math.max(1, hitsPerKeyword), 20);

        List<BatchKeywordResult> results = new ArrayList<>(keywords.size());
        int matched = 0;
        long totalHits = 0;
        for (String keyword : keywords) {
            SearchResponse response = searchService.search(keyword, assetId, null, tag, 1, limit, ip);
            double bestScore = response.hits().stream().mapToDouble(SearchHit::score).max().orElse(0D);
            if (response.totalHits() > 0) {
                matched++;
            }
            totalHits += response.totalHits();
            results.add(new BatchKeywordResult(keyword, (int) response.totalHits(), response.totalSheets(), bestScore,
                    response.hits()));
        }
        return new BatchSearchResponse(fileName == null ? "" : fileName, keywords.size(), matched, totalHits,
                System.currentTimeMillis() - start, results);
    }

    /** 解析关键词清单：一行一个关键词；csv 取每行第一列；xlsx 取第一个工作表第一列。 */
    public List<String> readKeywords(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new BizException(400, "关键词清单是空文件");
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new BizException(400, "关键词清单最大 2MB，请拆分后分批上传");
        }
        String ext = extOf(fileName);
        List<String> raw = switch (ext) {
            case "xlsx" -> readExcel(bytes);
            case "csv", "txt", "text" -> readPlain(bytes);
            default -> throw new BizException(415, "关键词清单支持 csv / txt / xlsx，当前：" + (ext.isEmpty() ? "未知格式" : ext));
        };

        Set<String> seen = new LinkedHashSet<>();
        List<String> keywords = new ArrayList<>();
        for (String line : raw) {
            String value = normalize(line);
            if (value.isEmpty() || HEADER_WORDS.contains(value.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (seen.add(value.toLowerCase(Locale.ROOT))) {
                keywords.add(value);
            }
        }
        if (keywords.isEmpty()) {
            throw new BizException(400, "清单里没有有效关键词（请一行写一个，如：张伟 北京）");
        }
        if (keywords.size() > MAX_KEYWORDS) {
            throw new BizException(400, "一次最多 " + MAX_KEYWORDS + " 个关键词，当前 " + keywords.size() + " 个");
        }
        return keywords;
    }

    /** 生成 Excel：Sheet1 汇总（关键词级），Sheet2 明细（行级，含命中列）。 */
    public byte[] export(BatchSearchResponse response) throws IOException {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle header = headerStyle(wb);
            CellStyle wrap = wb.createCellStyle();
            wrap.setWrapText(true);
            wrap.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.TOP);

            Sheet summary = wb.createSheet("检索汇总");
            String[] head1 = {"序号", "关键词", "命中行数", "涉及表数", "最高得分", "命中列", "状态"};
            writeHead(summary, header, head1);
            int r = 1;
            for (BatchKeywordResult item : response.results()) {
                Row row = summary.createRow(r);
                row.createCell(0).setCellValue(r);
                row.createCell(1).setCellValue(item.keyword());
                row.createCell(2).setCellValue(item.hitCount());
                row.createCell(3).setCellValue(item.sheetCount());
                row.createCell(4).setCellValue(round(item.bestScore()));
                row.createCell(5).setCellValue(joinColumns(item.hits()));
                row.createCell(6).setCellValue(item.hitCount() > 0 ? "命中" : "未命中");
                r++;
            }
            summary.createRow(r + 1).createCell(0)
                    .setCellValue("合计：" + response.keywordCount() + " 个关键词，命中 " + response.matchedKeywords()
                            + " 个，累计 " + response.totalHits() + " 行，耗时 " + response.costMs() + " ms");
            width(summary, new int[]{6, 26, 10, 10, 10, 34, 8});
            summary.createFreezePane(0, 1);

            Sheet detail = wb.createSheet("命中明细");
            String[] head2 = {"关键词", "文件", "工作表", "行号", "命中列", "得分", "行内容", "是否表头"};
            writeHead(detail, header, head2);
            int r2 = 1;
            for (BatchKeywordResult item : response.results()) {
                if (item.hits().isEmpty()) {
                    continue;
                }
                for (SearchHit hit : item.hits()) {
                    Row row = detail.createRow(r2);
                    row.createCell(0).setCellValue(item.keyword());
                    row.createCell(1).setCellValue(hit.assetName());
                    row.createCell(2).setCellValue(hit.sheetName());
                    row.createCell(3).setCellValue(hit.rowNo());
                    row.createCell(4).setCellValue(String.join("、", hit.hitColumns()));
                    row.createCell(5).setCellValue(round(hit.score()));
                    Cell content = row.createCell(6);
                    content.setCellValue(String.join(" | ", hit.cells()));
                    content.setCellStyle(wrap);
                    row.createCell(7).setCellValue(hit.header() ? "是" : "");
                    r2++;
                }
            }
            width(detail, new int[]{20, 24, 14, 8, 22, 8, 60, 10});
            detail.createFreezePane(0, 1);

            wb.write(out);
            return out.toByteArray();
        }
    }

    private List<String> readPlain(byte[] bytes) {
        String text = TextUtil.decode(bytes).replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            lines.add(firstField(line));
        }
        return lines;
    }

    private List<String> readExcel(byte[] bytes) {
        DataFormatter formatter = new DataFormatter();
        List<String> values = new ArrayList<>();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            if (wb.getNumberOfSheets() == 0) {
                return values;
            }
            Sheet sheet = wb.getSheetAt(0);
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < Math.min(row.getLastCellNum(), 4); c++) {
                    Cell cell = row.getCell(c);
                    cells.add(cell == null ? "" : formatter.formatCellValue(cell));
                }
                values.add(firstField(String.join(",", cells)));
            }
        } catch (IOException | RuntimeException e) {
            throw new BizException(400, "关键词 xlsx 解析失败：" + e.getMessage());
        }
        return values;
    }

    /** csv 一行可能是多列，只取第一列，避免把逗号后面的备注当成关键词。 */
    private String firstField(String line) {
        String value = line == null ? "" : line;
        for (String sep : new String[]{",", "\t", ";", "，"}) {
            int idx = value.indexOf(sep);
            if (idx >= 0) {
                value = value.substring(0, idx);
            }
        }
        return value;
    }

    private String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.replace("\uFEFF", "").trim();
        if (value.length() > 100) {
            value = value.substring(0, 100);
        }
        return value;
    }

    private String extOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int idx = fileName.lastIndexOf('.');
        return idx < 0 ? "" : fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    private String joinColumns(List<SearchHit> hits) {
        Map<String, Boolean> columns = new LinkedHashMap<>();
        for (SearchHit hit : hits) {
            for (String column : hit.hitColumns()) {
                columns.put(column, Boolean.TRUE);
            }
        }
        return String.join("、", columns.keySet());
    }

    private double round(double value) {
        return Math.round(value * 100) / 100D;
    }

    private CellStyle headerStyle(Workbook wb) {
        CellStyle style = wb.createCellStyle();
        Font font = wb.createFont();
        font.setBold(true);
        style.setFont(font);
        style.setFillForegroundColor(org.apache.poi.ss.usermodel.IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
        return style;
    }

    private void writeHead(Sheet sheet, CellStyle style, String[] titles) {
        Row row = sheet.createRow(0);
        for (int i = 0; i < titles.length; i++) {
            Cell cell = row.createCell(i);
            cell.setCellValue(titles[i]);
            cell.setCellStyle(style);
        }
        sheet.setAutoFilter(new CellRangeAddress(0, 0, 0, titles.length - 1));
    }

    private void width(Sheet sheet, int[] widths) {
        for (int i = 0; i < widths.length; i++) {
            sheet.setColumnWidth(i, widths[i] * 256);
        }
    }
}
