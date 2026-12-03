package com.tablehub.dto;

/** 工作表内部的"小表格"：连续非空行构成的一块，例如整份试卷里的"经济学基础-3"那一卷。 */
public record SheetBlock(
        int no,
        int startRowNo,
        int endRowNo,
        int rowCount,
        String caption
) {
}
