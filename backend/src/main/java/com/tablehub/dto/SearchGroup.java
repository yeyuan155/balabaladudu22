package com.tablehub.dto;

import java.util.List;

/** 按"表格 + 工作表"聚合后的结果分组。 */
public record SearchGroup(
        Long assetId,
        String assetName,
        Long sheetId,
        String sheetName,
        int hitCount,
        double bestScore,
        List<String> hitColumns
) {
}
