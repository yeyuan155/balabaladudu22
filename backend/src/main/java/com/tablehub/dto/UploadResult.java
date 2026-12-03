package com.tablehub.dto;

public record UploadResult(
        Long assetId,
        String name,
        String status,
        int sheetCount,
        int rowCount,
        boolean duplicate,
        String message
) {
}
