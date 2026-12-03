package com.tablehub.parse;

import java.util.List;

public record ParseResult(List<ParsedSheet> sheets, String note) {
}
