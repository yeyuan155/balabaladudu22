package com.tablehub.dto;

import java.util.List;

/** 级联收窄的一步：这题在多少张表里搜、命中多少行、命中后又收窄到哪几张表。 */
public record TemplateStepView(
        int no,
        String keyword,
        int scopeBefore,
        int hitCount,
        int scopeAfter,
        List<String> scopeAfterNames,
        String note
) {
}
