package com.tablehub.parse;

import com.tablehub.common.BizException;
import org.springframework.stereotype.Service;

import java.io.File;
import java.util.List;

/** 按扩展名分发给具体解析器。新增格式时只需实现 TableParser 并注册为 Bean。 */
@Service
public class ParseRouter {

    private final List<TableParser> parsers;

    public ParseRouter(List<TableParser> parsers) {
        this.parsers = parsers;
    }

    public ParseResult parse(String ext, File file) throws Exception {
        String normalized = ext == null ? "" : ext.toLowerCase();
        for (TableParser parser : parsers) {
            if (parser.supports(normalized)) {
                return parser.parse(file);
            }
        }
        throw new BizException(415, "暂不支持的文件类型 ." + normalized + "（支持 xlsx/xls/xlsm/csv/tsv/docx/pdf/png/jpg 等）");
    }
}
