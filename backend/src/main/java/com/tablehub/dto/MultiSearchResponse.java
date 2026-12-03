package com.tablehub.dto;

import java.util.List;

/**
 * 一个搜索栏里放多个关键词：每个关键词各查一次，结果按关键词依次返回，前端纵向排开。
 */
public record MultiSearchResponse(
        int queryCount,
        long totalHits,
        long costMs,
        List<SearchResponse> items
) {
}
