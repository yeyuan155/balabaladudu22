package com.tablehub.dto;

import java.util.List;

/** 模板里的一题：题号 + 搜索关键词 + 命中行。 */
public record TemplateQuestionView(
        int no,
        String keyword,
        int hitCount,
        List<SearchHit> hits
) {
}
