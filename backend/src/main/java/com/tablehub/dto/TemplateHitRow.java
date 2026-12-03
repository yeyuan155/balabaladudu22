package com.tablehub.dto;

import java.util.List;

/**
 * 汇总表里的一行：某道题在"某张工作表里的某个小表格"某行的命中。
 * block* 字段给出该小表格的序号与行范围，打开定位时也能标出来。
 */
public record TemplateHitRow(
        int no,
        String keyword,
        long assetId,
        String assetName,
        long sheetId,
        String sheetName,
        int sheetIndex,
        long rowId,
        int rowNo,
        List<String> hitColumns,
        double score,
        List<String> cells,
        List<String> columns,
        int blockNo,
        int blockStart,
        int blockEnd,
        String blockCaption
) {
}
