package com.tablehub.parse;

import java.io.File;

public interface TableParser {

    boolean supports(String ext);

    ParseResult parse(File file) throws Exception;
}
