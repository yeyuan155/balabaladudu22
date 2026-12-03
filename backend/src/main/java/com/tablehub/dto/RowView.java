package com.tablehub.dto;

import java.util.List;

public record RowView(int rowNo, boolean header, List<String> cells) {
}
