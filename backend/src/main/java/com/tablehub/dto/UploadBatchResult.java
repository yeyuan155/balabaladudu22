package com.tablehub.dto;

import java.util.List;

/** 多文件上传的汇总结果：逐个文件成败都回显，不因为其中一份失败就整批失败。 */
public record UploadBatchResult(
        int total,
        int success,
        int duplicated,
        int failed,
        List<Item> items
) {

    /** 单个文件的结果；failed=true 时 message 是失败原因 */
    public record Item(
            String fileName,
            boolean ok,
            boolean duplicate,
            Long assetId,
            int sheetCount,
            int rowCount,
            String message
    ) {
    }
}
