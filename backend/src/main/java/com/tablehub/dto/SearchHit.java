package com.tablehub.dto;

import java.util.List;

/** 一条命中记录：定位到具体工作表的具体行，并标出命中列。 */
public record SearchHit(
        Long rowId,
        Long assetId,
        String assetName,
        Long sheetId,
        String sheetName,
        int rowNo,
        boolean header,
        List<String> cells,
        List<String> hitColumns,
        double score
) {
}
