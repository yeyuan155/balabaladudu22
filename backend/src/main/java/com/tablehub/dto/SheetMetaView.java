package com.tablehub.dto;

import java.util.List;

/** 命中结果需要渲染表头，这里回传列名。 */
public record SheetMetaView(Long sheetId, String assetName, String sheetName, List<String> columns) {
}
