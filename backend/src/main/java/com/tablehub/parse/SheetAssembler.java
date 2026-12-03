package com.tablehub.parse;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 把"原始文本行"归一成标准表格：去掉尾部空列、识别表头、补齐列宽。
 * Excel / CSV / Word / PDF / OCR 共用同一套规则，保证入库结构一致。
 */
public final class SheetAssembler {

    /** 常见表头词：用来把"科目+班级"这种标题行跳过去，把真正的表头认出来 */
    private static final List<String> HEADER_HINTS = List.of(
            "题号", "题目", "试题", "题干", "答案", "正确答案", "选项", "序号",
            "学号", "姓名", "分值", "得分", "成绩", "班级", "专业");

    private SheetAssembler() {
    }

    public static ParsedSheet build(String name, List<RowLine> raws, double confidence) {
        List<RowLine> trimmed = new ArrayList<>(raws.size());
        int maxCols = 0;
        for (RowLine raw : raws) {
            List<String> cells = trimTrailingBlank(raw.cells());
            if (cells.isEmpty()) {
                continue;
            }
            trimmed.add(new RowLine(raw.rowNo(), cells));
            maxCols = Math.max(maxCols, cells.size());
        }
        if (trimmed.isEmpty() || maxCols == 0) {
            return new ParsedSheet(name, List.of(), List.of(), false, 0, confidence);
        }

        int headerIdx = detectHeader(trimmed);

        boolean hasHeader = headerIdx >= 0;
        int headerRowNo = 0;
        List<String> columns = new ArrayList<>(maxCols);
        if (hasHeader) {
            RowLine header = trimmed.get(headerIdx);
            headerRowNo = header.rowNo();
            for (int c = 0; c < maxCols; c++) {
                String v = c < header.cells().size() ? header.cells().get(c).trim() : "";
                columns.add(v.isEmpty() ? "列" + (c + 1) : v);
            }
        } else {
            for (int c = 0; c < maxCols; c++) {
                columns.add("列" + (c + 1));
            }
        }

        List<RowLine> normalized = new ArrayList<>(trimmed.size());
        for (RowLine row : trimmed) {
            List<String> cells = new ArrayList<>(row.cells());
            while (cells.size() < maxCols) {
                cells.add("");
            }
            normalized.add(new RowLine(row.rowNo(), cells));
        }
        return new ParsedSheet(name, columns, normalized, hasHeader, headerRowNo, confidence);
    }

    /**
     * 表头判定：
     * 1. 前 10 行里，优先选"含题号/题目/答案这类表头词最多"的那一行（至少 2 个），
     *    这样"第 1 行是科目+班级标题、第 2 行才是表头"的表不会被认错；
     * 2. 一行里并排多套表头时（题号|题目|答案|题号|题目|答案），按原样保留重复列名；
     * 3. 都不含表头词时，退回旧规则：第一行"非空单元格 >= 2"。
     */
    private static int detectHeader(List<RowLine> rows) {
        int scan = Math.min(rows.size(), 10);
        int bestIdx = -1;
        int bestScore = 0;
        for (int i = 0; i < scan; i++) {
            int score = headerScore(rows.get(i).cells());
            if (score > bestScore) {
                bestScore = score;
                bestIdx = i;
            }
        }
        if (bestScore >= 2) {
            return bestIdx;
        }
        for (int i = 0; i < scan; i++) {
            if (nonBlankCount(rows.get(i).cells()) >= 2) {
                return i;
            }
        }
        return -1;
    }

    /** 一行里命中的表头词种类数（同一个词重复出现只算一次） */
    private static int headerScore(List<String> cells) {
        Set<String> hit = new LinkedHashSet<>();
        for (String cell : cells) {
            if (cell == null) {
                continue;
            }
            String value = cell.trim();
            if (value.isEmpty() || value.length() > 12) {
                continue;
            }
            for (String hint : HEADER_HINTS) {
                if (value.equals(hint) || value.contains(hint)) {
                    hit.add(hint);
                    break;
                }
            }
        }
        return hit.size();
    }

    private static List<String> trimTrailingBlank(List<String> source) {
        List<String> cells = new ArrayList<>(source.size());
        for (String s : source) {
            cells.add(s == null ? "" : s.trim());
        }
        int end = cells.size();
        while (end > 0 && cells.get(end - 1).isEmpty()) {
            end--;
        }
        return cells.subList(0, end);
    }

    private static int nonBlankCount(List<String> cells) {
        int n = 0;
        for (String s : cells) {
            if (s != null && !s.trim().isEmpty()) {
                n++;
            }
        }
        return n;
    }
}
