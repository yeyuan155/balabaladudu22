package com.tablehub.dto;

import java.util.List;

/** 批量关键词检索的整体结果。 */
public record BatchSearchResponse(
        String fileName,
        int keywordCount,
        int matchedKeywords,
        long totalHits,
        long costMs,
        List<BatchKeywordResult> results
) {
}
