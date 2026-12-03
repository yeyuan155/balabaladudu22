package com.tablehub.dto;

import java.util.List;

/** 批量检索中单个关键词的结果：命中行数、涉及表数、最高得分，以及前若干条命中明细。 */
public record BatchKeywordResult(
        String keyword,
        int hitCount,
        int sheetCount,
        double bestScore,
        List<SearchHit> hits
) {
}
