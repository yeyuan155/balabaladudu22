package com.tablehub.parse;

import com.tablehub.common.BizException;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** .docx：文档内的每个表格归一成一张表。.doc（二进制）不支持，提示另存为 docx。 */
@Component
public class DocxParser implements TableParser {

    @Override
    public boolean supports(String ext) {
        return "docx".equals(ext);
    }

    @Override
    public ParseResult parse(File file) throws Exception {
        List<ParsedSheet> sheets = new ArrayList<>();
        try (InputStream in = Files.newInputStream(file.toPath());
             XWPFDocument doc = new XWPFDocument(in)) {
            List<XWPFTable> tables = doc.getTables();
            if (tables.isEmpty()) {
                throw new BizException(422, "Word 文档里没有找到表格，请确认内容是否为纯文字段落");
            }
            for (int i = 0; i < tables.size(); i++) {
                XWPFTable table = tables.get(i);
                List<RowLine> rows = new ArrayList<>();
                int rowNo = 0;
                for (XWPFTableRow row : table.getRows()) {
                    rowNo++;
                    List<String> cells = new ArrayList<>();
                    boolean any = false;
                    for (XWPFTableCell cell : row.getTableCells()) {
                        String v = cell.getText() == null ? "" : cell.getText().trim();
                        cells.add(v);
                        if (!v.isEmpty()) {
                            any = true;
                        }
                    }
                    if (!any) {
                        continue;
                    }
                    rows.add(new RowLine(rowNo, cells));
                }
                sheets.add(SheetAssembler.build("表格" + (i + 1), rows, 1.0));
            }
        }
        return new ParseResult(sheets, "docx");
    }
}
