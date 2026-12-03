package com.tablehub.dto;

import java.util.List;

public record SearchResponse(
        String query,
        List<String> keywords,
        long totalHits,
        int totalSheets,
        int page,
        int size,
        long costMs,
        boolean truncated,
        List<SheetMetaView> sheetMetas,
        List<SearchGroup> groups,
        List<SearchHit> hits
) {
}
