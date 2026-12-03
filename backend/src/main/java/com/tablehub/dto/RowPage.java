package com.tablehub.dto;

import java.util.List;

public record RowPage(List<RowView> rows, List<String> columns, long total, int page, int size) {
}
