package com.tablehub.dto;

import com.tablehub.domain.SheetInfo;

public record SheetView(
        Long id,
        String name,
        Integer headerRowNo,
        Integer rowCount,
        Integer colCount,
        Double confidence
) {

    public static SheetView of(SheetInfo s) {
        return new SheetView(s.getId(), s.getSheetName(), s.getHeaderRowNo(),
                s.getRowCount(), s.getColCount(), s.getConfidence());
    }
}
