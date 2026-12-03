package com.tablehub.dto;

import com.tablehub.domain.TableAsset;

import java.time.LocalDateTime;

public record AssetSummary(
        Long id,
        String name,
        String ext,
        Long fileSize,
        String status,
        Integer sheetCount,
        Integer rowCount,
        String tags,
        String errorMsg,
        String createdBy,
        LocalDateTime createdAt
) {

    public static AssetSummary of(TableAsset a) {
        return new AssetSummary(
                a.getId(), a.getName(), a.getExt(), a.getFileSize(), a.getStatus(),
                a.getSheetCount(), a.getRowCount(), a.getTags(), a.getErrorMsg(),
                a.getCreatedBy(), a.getCreatedAt()
        );
    }
}
