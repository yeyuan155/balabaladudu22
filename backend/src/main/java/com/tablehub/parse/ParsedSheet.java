package com.tablehub.parse;

import java.util.List;

/**
 * 一个可检索的表格单元：xlsx 的一个 sheet、docx 的一个表格、pdf 的一页，都归一到这里。
 */
public record ParsedSheet(
        String name,
        List<String> columns,
        List<RowLine> rows,
        boolean hasHeader,
        int headerRowNo,
        double confidence
) {
}
