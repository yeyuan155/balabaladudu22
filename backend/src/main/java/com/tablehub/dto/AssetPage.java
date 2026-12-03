package com.tablehub.dto;

import java.util.List;

public record AssetPage(List<AssetSummary> items, long total, int page, int size) {
}
