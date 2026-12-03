package com.tablehub.parse;

import com.tablehub.util.TextUtil;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.StringReader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** CSV / TSV：自动识别 UTF-8 / GBK，整份文件作为一张表。 */
@Component
public class CsvParser implements TableParser {

    @Override
    public boolean supports(String ext) {
        return "csv".equals(ext) || "tsv".equals(ext);
    }

    @Override
    public ParseResult parse(File file) throws Exception {
        String text = TextUtil.decode(Files.readAllBytes(file.toPath()));
        char delimiter = file.getName().toLowerCase().endsWith(".tsv") ? '\t' : ',';

        CSVFormat format = CSVFormat.DEFAULT.builder()
                .setDelimiter(delimiter)
                .setIgnoreEmptyLines(false)
                .build();

        List<RowLine> rows = new ArrayList<>();
        try (CSVParser parser = format.parse(new StringReader(text))) {
            int rowNo = 0;
            for (CSVRecord record : parser) {
                rowNo++;
                List<String> cells = new ArrayList<>(record.size());
                boolean any = false;
                for (int i = 0; i < record.size(); i++) {
                    String v = record.get(i) == null ? "" : record.get(i).trim();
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
        }
        return new ParseResult(List.of(SheetAssembler.build("CSV", rows, 1.0)), "csv");
    }
}
