package com.tablehub.dto;

import java.util.List;

public record AssetDetail(AssetSummary asset, List<SheetView> sheets) {
}
