package com.tablehub.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "t_table_row")
public class TableRow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "sheet_id", nullable = false)
    private Long sheetId;

    @Column(name = "row_no")
    private Integer rowNo;

    @Column(name = "row_text")
    private String rowText;

    @Column(name = "row_text_lc")
    private String rowTextLc;

    @Column(name = "cells_json")
    private String cellsJson;

    @Column(name = "is_header")
    private Boolean header = Boolean.FALSE;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getSheetId() {
        return sheetId;
    }

    public void setSheetId(Long sheetId) {
        this.sheetId = sheetId;
    }

    public Integer getRowNo() {
        return rowNo;
    }

    public void setRowNo(Integer rowNo) {
        this.rowNo = rowNo;
    }

    public String getRowText() {
        return rowText;
    }

    public void setRowText(String rowText) {
        this.rowText = rowText;
    }

    public String getRowTextLc() {
        return rowTextLc;
    }

    public void setRowTextLc(String rowTextLc) {
        this.rowTextLc = rowTextLc;
    }

    public String getCellsJson() {
        return cellsJson;
    }

    public void setCellsJson(String cellsJson) {
        this.cellsJson = cellsJson;
    }

    public Boolean getHeader() {
        return header;
    }

    public void setHeader(Boolean header) {
        this.header = header;
    }
}
