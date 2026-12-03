package com.tablehub.parse;

import com.tablehub.common.BizException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF：按页抽取文本层，用"2 个以上空格 / Tab"切列。
 * 只能处理电子版 PDF；扫描件没有文本层，会提示改用 OCR。
 * 置信度标记为 0.35，前端会显示"结构可能不准"。
 */
@Component
public class PdfParser implements TableParser {

    @Override
    public boolean supports(String ext) {
        return "pdf".equals(ext);
    }

    @Override
    public ParseResult parse(File file) throws Exception {
        List<ParsedSheet> sheets = new ArrayList<>();
        int totalRows = 0;
        try (PDDocument doc = PDDocument.load(file)) {
            PDFTextStripper stripper = new PDFTextStripper();
            for (int p = 1; p <= doc.getNumberOfPages(); p++) {
                stripper.setStartPage(p);
                stripper.setEndPage(p);
                String text = stripper.getText(doc);
                List<RowLine> rows = new ArrayList<>();
                int rowNo = 0;
                for (String line : text.split("\r?\n")) {
                    String t = line.trim();
                    if (t.isEmpty()) {
                        continue;
                    }
                    rowNo++;
                    rows.add(new RowLine(rowNo, splitColumns(t)));
                }
                totalRows += rows.size();
                sheets.add(SheetAssembler.build("第" + p + "页", rows, 0.35));
            }
        }
        if (totalRows == 0) {
            throw new BizException(4002, "PDF 没有可提取的文本层，大概率是扫描件。请启用 OCR 服务，或改传 Excel/图片");
        }
        return new ParseResult(sheets, "pdf");
    }

    private List<String> splitColumns(String line) {
        String[] parts = line.split("\\t|\\s{2,}");
        List<String> cells = new ArrayList<>(parts.length);
        for (String part : parts) {
            cells.add(part.trim());
        }
        return cells;
    }
}
