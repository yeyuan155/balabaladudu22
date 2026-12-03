package com.tablehub.dto;

/** 按"科目名称"定位到的一张表（文件名 / 工作表名命中）。 */
public record TemplateTableView(
        Long assetId,
        String assetName,
        Long sheetId,
        String sheetName
) {
}
