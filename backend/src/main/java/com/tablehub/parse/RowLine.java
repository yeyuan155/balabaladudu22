package com.tablehub.parse;

import java.util.List;

/** 解析后的单行：rowNo 为文件内真实行号（1 起），cells 为单元格文本。 */
public record RowLine(int rowNo, List<String> cells) {
}
