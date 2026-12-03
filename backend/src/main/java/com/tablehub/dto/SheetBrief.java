package com.tablehub.dto;

import java.util.List;

/** 一张工作表的基本信息：所属文件、表名、序号、行数、列数、列名，以及内部小表格划分。 */
public record SheetBrief(
        long assetId,
        String assetName,
        long sheetId,
        String sheetName,
        int sheetIndex,
        long sheetCount,
        long rowCount,
        int colCount,
        List<String> columns,
        int blockCount,
        List<SheetBlock> blocks
) {
}
