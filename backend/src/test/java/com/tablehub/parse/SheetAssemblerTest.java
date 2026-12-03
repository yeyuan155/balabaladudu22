package com.tablehub.parse;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SheetAssemblerTest {

    private RowLine row(int no, String... cells) {
        return new RowLine(no, List.of(cells));
    }

    @Test
    void 跳过标题行把真正的表头认出来() {
        ParsedSheet sheet = SheetAssembler.build("管理学", List.of(
                row(1, "2024 学年管理学试卷", "", ""),
                row(2, "题号", "题目", "答案"),
                row(3, "1", "计划职能的核心是什么", "明确目标"),
                row(4, "2", "组织设计的原则", "分工协作")
        ), 0.9);
        assertTrue(sheet.hasHeader());
        assertEquals(2, sheet.headerRowNo());
        assertEquals(List.of("题号", "题目", "答案"), sheet.columns());
    }

    @Test
    void 并排两套表头时保留重复列名() {
        ParsedSheet sheet = SheetAssembler.build("多栏", List.of(
                row(1, "题号", "题目", "答案", "题号", "题目", "答案"),
                row(2, "1", "甲", "A", "1", "乙", "B")
        ), 0.9);
        assertEquals(List.of("题号", "题目", "答案", "题号", "题目", "答案"), sheet.columns());
    }

    @Test
    void 没有表头词时退回第一行非空两列以上() {
        ParsedSheet sheet = SheetAssembler.build("无表头", List.of(
                row(1, "甲", "乙"),
                row(2, "1", "2")
        ), 0.5);
        assertTrue(sheet.hasHeader());
        assertEquals(1, sheet.headerRowNo());
    }

    @Test
    void 单列内容不当作表头() {
        ParsedSheet sheet = SheetAssembler.build("单列", List.of(
                row(1, "第一段"),
                row(2, "第二段")
        ), 0.5);
        assertFalse(sheet.hasHeader());
        assertEquals(List.of("列1"), sheet.columns());
    }
}
