package com.tablehub.dto;

import java.util.List;

/**
 * 模板检索结果。
 * "科目名称"只匹配文件名 / 工作表名；各题关键词按顺序做"小表级级联收窄"：
 * 上一题在一批小表格里命中，下一题就只在这些小表格里搜，最终收敛到同一张小表格。
 */
public record TemplateSearchResponse(
        String subject,
        List<TemplateTableView> tables,
        List<TemplateQuestionView> questions,
        List<SheetMetaView> sheetMetas,
        List<SheetBrief> sheets,
        List<TemplateHitRow> rows,
        List<TemplateStepView> steps,
        Long finalSheetId,
        SheetBlock finalBlock,
        long costMs,
        String hint
) {
}
