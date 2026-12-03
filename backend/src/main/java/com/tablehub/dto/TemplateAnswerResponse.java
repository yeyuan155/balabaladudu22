package com.tablehub.dto;

import java.util.List;

/**
 * 逐题匹配的答案结果：每道题一条，带出处（哪份文件、哪张表、第几张小表、第几行）。
 * 同时带上最终命中的那张小表的标识，前端可以直接把这张小表整张画出来（和模板检索一致）。
 */
public record TemplateAnswerResponse(
        String subject,
        List<Item> items,
        int tableCount,
        long assetId,
        String assetName,
        long sheetId,
        String sheetName,
        int blockNo,
        String blockCaption,
        int blockStart,
        int blockEnd,
        long costMs,
        String hint
) {

    /** 单题的答案；found=false 表示这道题在最终小表里没命中，answer 为空。 */
    public record Item(
            int no,
            String question,
            boolean found,
            String answer,
            String answerColumn,
            String assetName,
            String sheetName,
            int rowNo,
            int blockNo,
            List<String> columns,
            List<String> cells,
            List<String> hitColumns,
            double score
    ) {
    }
}
