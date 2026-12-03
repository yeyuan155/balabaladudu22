package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.config.AppProperties;
import com.tablehub.domain.SheetInfo;
import com.tablehub.domain.TableAsset;
import com.tablehub.repo.AssetRepository;
import com.tablehub.repo.SheetRepository;
import com.tablehub.storage.StorageService;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.awt.Desktop;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用本机 WPS/Excel 打开命中的工作表：
 * 不是重新生成一份"简化表"，而是复制原文件（保留列宽、行高、合并单元格、边框、字体），
 * 只在副本里给命中行加黄色底纹，再把工作表设为当前表、把光标放到首个命中行，
 * 然后交给系统默认程序打开——排版与原文件一致，高亮也还在。
 */
@Service
public class SystemOpenService {

    private static final Logger log = LoggerFactory.getLogger(SystemOpenService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final int MAX_HIGHLIGHT_ROWS = 500;

    private final AssetRepository assetRepository;
    private final SheetRepository sheetRepository;
    private final StorageService storageService;
    private final AppProperties props;

    public SystemOpenService(AssetRepository assetRepository,
                             SheetRepository sheetRepository,
                             StorageService storageService,
                             AppProperties props) {
        this.assetRepository = assetRepository;
        this.sheetRepository = sheetRepository;
        this.storageService = storageService;
        this.props = props;
    }

    public record OpenResult(String fileName, String path, boolean launched, String note) {
    }

    public OpenResult openHighlighted(Long assetId, Long sheetId, List<Integer> rowNos, String cellSpec,
                                      List<String> keywords, Integer focusRow, Integer fromRow, Integer toRow) {
        if (!props.isOpenWithSystem()) {
            throw new BizException(403, "后端已关闭「用本机程序打开」功能（app.open-with-system=false）");
        }
        TableAsset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new BizException(404, "文件不存在：" + assetId));
        SheetInfo sheet = sheetRepository.findById(sheetId)
                .orElseThrow(() -> new BizException(404, "工作表不存在：" + sheetId));
        if (!sheet.getAssetId().equals(assetId)) {
            throw new BizException(404, "工作表不属于该文件");
        }
        String ext = asset.getExt() == null ? "" : asset.getExt().toLowerCase();
        if (!ext.equals("xlsx") && !ext.equals("xls")) {
            throw new BizException(400, "只有 xlsx / xls 才能用 WPS 打开，当前文件是 " + ext);
        }
        Path source = storageService.resolve(asset.getStoragePath());
        if (!Files.exists(source)) {
            throw new BizException(404, "原文件已不在磁盘上：" + source);
        }

        // 行号 → 需要高亮的列（0 基）。前端优先给精确坐标；没给就用关键词在单元格里找
        Map<Integer, Set<Integer>> rowCols = parseCellSpec(cellSpec);
        Set<Integer> wanted = new LinkedHashSet<>();
        for (Integer rowNo : rowNos == null ? List.<Integer>of() : rowNos) {
            if (rowNo != null && rowNo > 0) {
                wanted.add(rowNo);
            }
        }
        wanted.addAll(rowCols.keySet());
        if (wanted.size() > MAX_HIGHLIGHT_ROWS) {
            throw new BizException(400, "一次最多高亮 " + MAX_HIGHLIGHT_ROWS + " 行");
        }

        // 高亮范围：给了小表行区间就只扫这个区间；否则整张表
        int scopeStart = (fromRow != null && fromRow > 0) ? fromRow : 1;
        int scopeEnd = (toRow != null && toRow > 0) ? toRow : Integer.MAX_VALUE;
        boolean scoped = (fromRow != null && fromRow > 0) || (toRow != null && toRow > 0);
        int focus = (focusRow != null && focusRow > 0) ? focusRow : (scoped ? scopeStart : 0);
        Path outDir = storageService.resolve("open");
        Path target;
        int painted = 0;
        try {
            Files.createDirectories(outDir);
            String base = stripExt(asset.getName());
            String sheetName = sheet.getSheetName() == null || sheet.getSheetName().isBlank() ? "sheet" : sheet.getSheetName();
            String fileName = safe(base + "_" + sheetName + "_命中高亮_" + LocalDateTime.now().format(TS) + "." + ext);
            target = outDir.resolve(fileName);

            try (InputStream in = Files.newInputStream(source);
                 Workbook wb = WorkbookFactory.create(in);
                 OutputStream out = Files.newOutputStream(target)) {

                int sheetIndex = sheet.getSheetIndex() == null ? 0 : sheet.getSheetIndex();
                if (sheetIndex < 0 || sheetIndex >= wb.getNumberOfSheets()) {
                    throw new BizException(400, "工作表序号超出范围：" + sheetIndex);
                }
                Sheet targetSheet = wb.getSheetAt(sheetIndex);
                int[] firstCell = {-1, -1};
                painted = highlightCells(wb, targetSheet, rowCols, keywords, scopeStart, scopeEnd, firstCell);

                // 打开时直接落在命中的那张表、并把光标放到目标行（小表起始行或首个命中单元格）
                wb.setActiveSheet(sheetIndex);
                List<Integer> sorted = new ArrayList<>(wanted);
                sorted.sort(Integer::compareTo);
                if (focus <= 0 && !sorted.isEmpty()) {
                    focus = sorted.get(0);
                }
                if (focus <= 0 && firstCell[0] > 0) {
                    focus = firstCell[0];
                }
                if (focus > 0) {
                    Set<Integer> cols = rowCols.get(focus);
                    int targetCol = firstCell[0] == focus
                            ? firstCell[1]
                            : (cols == null || cols.isEmpty() ? 0 : cols.stream().min(Integer::compareTo).orElse(0));
                    targetSheet.setActiveCell(new CellAddress(focus - 1, targetCol));
                    // 原文件保存时的滚动位置（topLeftCell）可能停在表格中部，覆盖掉，
                    // 否则 WPS 打开后虽然选中了目标行，可视区却在别处
                    if (targetSheet instanceof org.apache.poi.xssf.usermodel.XSSFSheet xssf) {
                        xssf.getCTWorksheet().getSheetViews().getSheetViewArray(0)
                                .setTopLeftCell("A" + focus);
                    }
                }
                wb.write(out);
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(500, "生成高亮副本失败：" + e.getMessage());
        }

        boolean launched = launch(target.toFile());
        pruneOpenDir(outDir);
        String note = launched
                ? "已交给系统默认程序打开（WPS/Excel），只高亮命中的 " + painted + " 个单元格，排版与原文件一致"
                : "已生成高亮副本（命中 " + painted + " 个单元格），但没能自动拉起程序，请手动打开该路径";        return new OpenResult(target.getFileName().toString(), target.toAbsolutePath().toString(), launched, note);
    }

    /**
     * 只把这一个小表做成新文件再用 WPS 打开（使用者用）：
     * 新建一个工作簿，只搬运 startRow..endRow 这段的单元格、样式、列宽、行高与范围内的合并单元格，
     * 命中单元格涂黄，打开后看到的就是这一张小表，同一工作表里别的卷子不会出现。
     */
    public OpenResult openBlockOnly(Long assetId, Long sheetId, int startRow, int endRow, String label,
                                    String cellSpec, List<String> keywords, Integer focusRow) {
        if (!props.isOpenWithSystem()) {
            throw new BizException(403, "后端已关闭「用本机程序打开」功能（app.open-with-system=false）");
        }
        if (startRow <= 0 || endRow < startRow) {
            throw new BizException(400, "小表行区间不合法：" + startRow + "–" + endRow);
        }
        if (endRow - startRow + 1 > MAX_HIGHLIGHT_ROWS) {
            throw new BizException(400, "这张小表有 " + (endRow - startRow + 1) + " 行，超过 " + MAX_HIGHLIGHT_ROWS + " 行，不能在本地打开");
        }
        TableAsset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new BizException(404, "文件不存在：" + assetId));
        SheetInfo sheet = sheetRepository.findById(sheetId)
                .orElseThrow(() -> new BizException(404, "工作表不存在：" + sheetId));
        if (!sheet.getAssetId().equals(assetId)) {
            throw new BizException(404, "工作表不属于该文件");
        }
        String ext = asset.getExt() == null ? "" : asset.getExt().toLowerCase();
        if (!ext.equals("xlsx") && !ext.equals("xls")) {
            throw new BizException(400, "只有 xlsx / xls 才能用 WPS 打开，当前文件是 " + ext);
        }
        Path source = storageService.resolve(asset.getStoragePath());
        if (!Files.exists(source)) {
            throw new BizException(404, "原文件已不在磁盘上：" + source);
        }

        Map<Integer, Set<Integer>> rowCols = parseCellSpec(cellSpec);
        Path outDir = storageService.resolve("open");
        Path target;
        int painted;
        try {
            Files.createDirectories(outDir);
            String base = stripExt(asset.getName());
            String tag = (label == null || label.isBlank()) ? ("第" + startRow + "-" + endRow + "行") : label;
            // 副本与源文件同格式： .xls 的样式（HSSF）不能复制到 .xlsx（XSSF）里，跨格式会直接报错
            String outExt = "xls".equals(ext) ? "xls" : "xlsx";
            String fileName = safe(base + "_小表_" + tag + "_" + LocalDateTime.now().format(TS) + "." + outExt);
            target = outDir.resolve(fileName);

            try (InputStream in = Files.newInputStream(source);
                 Workbook src = WorkbookFactory.create(in)) {
                int sheetIndex = sheet.getSheetIndex() == null ? 0 : sheet.getSheetIndex();
                if (sheetIndex < 0 || sheetIndex >= src.getNumberOfSheets()) {
                    throw new BizException(400, "工作表序号超出范围：" + sheetIndex);
                }
                Sheet srcSheet = src.getSheetAt(sheetIndex);
                String sheetName = srcSheet.getSheetName() == null || srcSheet.getSheetName().isBlank()
                        ? "小表" : srcSheet.getSheetName();

                try (org.apache.poi.ss.usermodel.Workbook dest = "xls".equals(outExt)
                        ? new org.apache.poi.hssf.usermodel.HSSFWorkbook()
                        : new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
                    Sheet destSheet = dest.createSheet(sheetName);
                    Map<Integer, org.apache.poi.ss.usermodel.CellStyle> styleCache = new HashMap<>();
                    DataFormatter formatter = new DataFormatter();
                    int destRowIdx = 0;
                    painted = 0;
                    int focusDestRow = -1;
                    int focusCol = -1;

                    for (int rowNo = startRow; rowNo <= endRow; rowNo++, destRowIdx++) {
                        Row srcRow = srcSheet.getRow(rowNo - 1);
                        Row destRow = destSheet.createRow(destRowIdx);
                        if (srcRow == null) {
                            continue;
                        }
                        destRow.setHeight(srcRow.getHeight());
                        boolean keywordMatched = keywords != null && !keywords.isEmpty();
                        Set<Integer> cols = keywordMatched ? Set.of() : rowCols.getOrDefault(rowNo, Set.of());

                        short last = srcRow.getLastCellNum();
                        for (int c = 0; c < last; c++) {
                            Cell srcCell = srcRow.getCell(c);
                            if (srcCell == null) {
                                continue;
                            }
                            Cell destCell = destRow.createCell(c, srcCell.getCellType());
                            copyCellValue(srcCell, destCell);
                            org.apache.poi.ss.usermodel.CellStyle srcStyle = srcCell.getCellStyle();
                            org.apache.poi.ss.usermodel.CellStyle destStyle = styleCache.computeIfAbsent(
                                    (int) srcStyle.getIndex(), key -> {
                                        org.apache.poi.ss.usermodel.CellStyle style = dest.createCellStyle();
                                        style.cloneStyleFrom(srcStyle);
                                        return style;
                                    });
                            destCell.setCellStyle(destStyle);

                            boolean hit;
                            if (keywordMatched) {
                                String text = formatter.formatCellValue(srcCell);
                                hit = text != null && !text.isBlank() && matchesAny(text, keywords);
                            } else {
                                hit = cols.contains(c);
                            }
                            if (hit) {
                                org.apache.poi.ss.usermodel.CellStyle hl = dest.createCellStyle();
                                hl.cloneStyleFrom(destCell.getCellStyle());
                                applyYellow(hl);
                                destCell.setCellStyle(hl);
                                painted++;
                                if (focusDestRow < 0) {
                                    focusDestRow = destRowIdx;
                                    focusCol = c;
                                }
                            }
                        }
                    }

                    // 列宽按原表搬过来，排版不至于全变成默认窄列
                    int maxCol = Math.max(0, srcSheet.getRow(startRow - 1) == null ? 0 : srcSheet.getRow(startRow - 1).getLastCellNum());
                    for (int c = 0; c < Math.max(maxCol, 1); c++) {
                        try {
                            destSheet.setColumnWidth(c, srcSheet.getColumnWidth(c));
                        } catch (Exception ignored) {
                            // 个别列取不到宽度就跳过
                        }
                    }

                    // 整体落在范围内的合并单元格才搬，行号平移
                    for (org.apache.poi.ss.util.CellRangeAddress region : srcSheet.getMergedRegions()) {
                        if (region.getFirstRow() + 1 < startRow || region.getLastRow() + 1 > endRow) {
                            continue;
                        }
                        try {
                            destSheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(
                                    region.getFirstRow() - (startRow - 1), region.getLastRow() - (startRow - 1),
                                    region.getFirstColumn(), region.getLastColumn()));
                        } catch (Exception ignored) {
                            // 重叠等异常不阻塞
                        }
                    }

                    int focus = (focusRow != null && focusRow > 0) ? focusRow - startRow : 0;
                    if (focus < 0) {
                        focus = focusDestRow >= 0 ? focusDestRow : 0;
                    }
                    destSheet.setActiveCell(new CellAddress(focus, focusCol >= 0 ? focusCol : 0));
                    dest.setActiveSheet(0);

                    try (OutputStream out = Files.newOutputStream(target)) {
                        dest.write(out);
                    }
                }
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(500, "生成小表副本失败：" + e.getMessage());
        }

        boolean launched = launch(target.toFile());
        pruneOpenDir(outDir);
        String note = "只含这一张小表（原第 " + startRow + "–" + endRow + " 行），高亮 " + painted + " 个单元格";
        return new OpenResult(target.getFileName().toString(), target.toAbsolutePath().toString(), launched, note);
    }

    private void copyCellValue(Cell src, Cell dest) {
        switch (src.getCellType()) {
            case FORMULA -> dest.setCellFormula(src.getCellFormula());
            case NUMERIC -> {
                if (org.apache.poi.ss.usermodel.DateUtil.isCellDateFormatted(src)) {
                    dest.setCellValue(src.getDateCellValue());
                } else {
                    dest.setCellValue(src.getNumericCellValue());
                }
            }
            case STRING -> dest.setCellValue(src.getStringCellValue());
            case BOOLEAN -> dest.setCellValue(src.getBooleanCellValue());
            case ERROR -> dest.setCellErrorValue(src.getErrorCellValue());
            default -> {
                // BLANK 不写值，样式照样保留
            }
        }
    }

    private boolean matchesAny(String text, List<String> keywords) {
        String lower = text.toLowerCase();
        for (String keyword : keywords) {
            if (keyword != null && !keyword.isBlank() && lower.contains(keyword.toLowerCase())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 只给命中的单元格加底色（不是整行）。
     * 扫描范围 = 小表区间（给了就只扫这一段）或整张表；范围内的单元格，
     * 只要文本命中任一关键词、或前端给了精确坐标，就涂黄。
     *
     * @return 实际涂了多少个单元格
     */
    private int highlightCells(Workbook wb, Sheet sheet, Map<Integer, Set<Integer>> rowCols,
                               List<String> keywords, int fromRow, int toRow, int[] firstCell) {
        Map<Short, CellStyle> styleCache = new HashMap<>();
        DataFormatter formatter = new DataFormatter();
        boolean byKeyword = keywords != null && !keywords.isEmpty();
        int lastRowNo = sheet.getLastRowNum() + 1;
        int end = toRow == Integer.MAX_VALUE ? lastRowNo : Math.min(toRow, lastRowNo);
        int start = Math.max(1, fromRow);
        int painted = 0;
        for (int rowNo = start; rowNo <= end; rowNo++) {
            Row row = sheet.getRow(rowNo - 1);
            if (row == null) {
                continue;
            }
            Set<Integer> cols;
            if (byKeyword) {
                // 有模板关键词就以单元格文本为准：同名表头（两张「题目」）也不会指错列
                cols = matchColumns(row, keywords, formatter);
            } else {
                cols = rowCols.getOrDefault(rowNo, Set.of());
            }
            for (Integer colIndex : cols) {
                if (colIndex == null || colIndex < 0) {
                    continue;
                }
                Cell cell = row.getCell(colIndex);
                if (cell == null) {
                    continue;
                }
                CellStyle origin = cell.getCellStyle();
                CellStyle copy = styleCache.computeIfAbsent(origin.getIndex(), idx -> {
                    CellStyle style = wb.createCellStyle();
                    style.cloneStyleFrom(origin);
                    applyYellow(style);
                    return style;
                });
                cell.setCellStyle(copy);
                if (firstCell[0] <= 0) {
                    firstCell[0] = rowNo;
                    firstCell[1] = colIndex;
                }
                painted++;
            }
        }
        return painted;
    }

    /** 关键词命中列：拿格式化后的单元格文本做包含匹配，避免数值/日期格式误判 */
    private Set<Integer> matchColumns(Row row, List<String> keywords, DataFormatter formatter) {
        Set<Integer> cols = new LinkedHashSet<>();
        if (keywords == null || keywords.isEmpty()) {
            return cols;
        }
        int first = Math.max(0, row.getFirstCellNum());
        int last = row.getLastCellNum();
        for (int c = first; c < last; c++) {
            Cell cell = row.getCell(c);
            if (cell == null) {
                continue;
            }
            String text = formatter.formatCellValue(cell);
            if (text == null || text.isBlank()) {
                continue;
            }
            String lower = text.toLowerCase();
            for (String keyword : keywords) {
                if (keyword == null || keyword.isBlank()) {
                    continue;
                }
                if (lower.contains(keyword.toLowerCase())) {
                    cols.add(c);
                    break;
                }
            }
        }
        return cols;
    }

    /** 解析 "45:1,2,4;47:1" 这种坐标串（列号 0 基，与 POI 一致） */
    private Map<Integer, Set<Integer>> parseCellSpec(String spec) {
        Map<Integer, Set<Integer>> map = new HashMap<>();
        if (spec == null || spec.isBlank()) {
            return map;
        }
        for (String segment : spec.split(";")) {
            if (segment.isBlank()) {
                continue;
            }
            String[] pair = segment.split(":");
            if (pair.length != 2) {
                continue;
            }
            try {
                int rowNo = Integer.parseInt(pair[0].trim());
                Set<Integer> cols = map.computeIfAbsent(rowNo, key -> new LinkedHashSet<>());
                for (String col : pair[1].split(",")) {
                    if (col.isBlank()) {
                        continue;
                    }
                    cols.add(Integer.parseInt(col.trim()));
                }
            } catch (NumberFormatException ignored) {
                // 非数字片段跳过
            }
        }
        return map;
    }

    /** 黄色底纹：xlsx 用显式 RGB（WPS/Excel 都稳），xls 退回调色板索引 */
    private void applyYellow(CellStyle style) {
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        try {
            org.apache.poi.xssf.usermodel.XSSFColor color = new org.apache.poi.xssf.usermodel.XSSFColor(
                    new java.awt.Color(255, 230, 102), new org.apache.poi.xssf.usermodel.DefaultIndexedColorMap());
            if (style instanceof org.apache.poi.xssf.usermodel.XSSFCellStyle xssfStyle) {
                xssfStyle.setFillForegroundColor(color);
                return;
            }
        } catch (Exception | LinkageError ignored) {
            // 不是 xlsx 或 POI 版本不支持时走调色板
        }
        style.setFillForegroundColor(IndexedColors.YELLOW.getIndex());
    }

    /** 只保留最近 20 份高亮副本，避免 storage/open 越堆越多 */
    private void pruneOpenDir(Path dir) {
        try (var stream = Files.list(dir)) {
            List<Path> files = stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".xlsx")
                            || p.getFileName().toString().toLowerCase().endsWith(".xls"))
                    .sorted((a, b) -> {
                        try {
                            return Files.getLastModifiedTime(b).compareTo(Files.getLastModifiedTime(a));
                        } catch (Exception e) {
                            return 0;
                        }
                    })
                    .toList();
            for (int i = 20; i < files.size(); i++) {
                try {
                    Files.deleteIfExists(files.get(i));
                } catch (Exception ignored) {
                    // 正被 WPS 打开的文件删不掉，下次再说
                }
            }
        } catch (Exception ignored) {
            // 清理失败不影响主流程
        }
    }

    private boolean launch(File file) {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop desktop = Desktop.getDesktop();
                if (desktop.isSupported(Desktop.Action.OPEN)) {
                    desktop.open(file);
                    return true;
                }
            }
        } catch (Exception e) {
            log.warn("Desktop.open 失败，改用系统命令打开：{}", e.getMessage());
        }
        // 命令行走的是 cmd /c start，路径里带 & | % ^ ! 等字符会被当成命令分隔/变量展开，
        // 文件名来自上传的表格名，不能假定干净：含这些字符时宁可不打开，也不拼命令行。
        String path = file.getAbsolutePath();
        if (SHELL_UNSAFE.matcher(path).find()) {
            log.warn("文件路径含有命令行特殊字符，已拒绝用命令打开：{}", path);
            return false;
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            ProcessBuilder pb;
            if (os.contains("win")) {
                pb = new ProcessBuilder("cmd", "/c", "start", "", file.getAbsolutePath());
            } else if (os.contains("mac")) {
                pb = new ProcessBuilder("open", file.getAbsolutePath());
            } else {
                pb = new ProcessBuilder("xdg-open", file.getAbsolutePath());
            }
            pb.redirectErrorStream(true);
            pb.start();
            return true;
        } catch (Exception e) {
            log.warn("调用系统命令打开失败：{}", e.getMessage());
            return false;
        }
    }

    private String stripExt(String name) {
        if (name == null || name.isBlank()) {
            return "表格";
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static final java.util.regex.Pattern SHELL_UNSAFE =
            java.util.regex.Pattern.compile("[&|<>^%!()\"'`\\r\\n]");

    private String safe(String name) {
        return name.replaceAll("[\\\\/:*?\"<>|&^%!()]", "_");
    }
}
