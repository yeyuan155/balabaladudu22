package com.tablehub.parse;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** xlsx / xls：逐 sheet 逐行读取，数字与日期用 DataFormatter 取显示值。 */
@Component
public class ExcelParser implements TableParser {

    @Override
    public boolean supports(String ext) {
        return "xlsx".equals(ext) || "xls".equals(ext) || "xlsm".equals(ext);
    }

    @Override
    public ParseResult parse(File file) throws Exception {
        DataFormatter formatter = new DataFormatter();
        List<ParsedSheet> sheets = new ArrayList<>();
        try (Workbook workbook = WorkbookFactory.create(file, null, true)) {
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                Sheet sheet = workbook.getSheetAt(i);
                List<RowLine> rows = new ArrayList<>();
                int last = sheet.getLastRowNum();
                for (int r = sheet.getFirstRowNum(); r <= last; r++) {
                    Row row = sheet.getRow(r);
                    if (row == null) {
                        continue;
                    }
                    int lastCell = row.getLastCellNum();
                    if (lastCell <= 0) {
                        continue;
                    }
                    List<String> cells = new ArrayList<>(lastCell);
                    boolean anyValue = false;
                    for (int c = 0; c < lastCell; c++) {
                        Cell cell = row.getCell(c, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
                        String value = cell == null ? "" : formatter.formatCellValue(cell).trim();
                        cells.add(value);
                        if (!value.isEmpty()) {
                            anyValue = true;
                        }
                    }
                    if (!anyValue) {
                        continue;
                    }
                    rows.add(new RowLine(r + 1, cells));
                }
                String sheetName = sheet.getSheetName();
                if (sheetName == null || sheetName.isBlank()) {
                    sheetName = "Sheet" + (i + 1);
                }
                sheets.add(SheetAssembler.build(sheetName, rows, 1.0));
            }
        }
        return new ParseResult(sheets, "excel");
    }
}
