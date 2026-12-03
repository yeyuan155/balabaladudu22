package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.domain.SubjectItem;
import com.tablehub.repo.SubjectRepository;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 科目库：管理者单独上传 / 维护科目清单；使用者注册时从这里选，勾选结果写进账号。
 */
@Service
public class SubjectService {

    private final SubjectRepository subjectRepository;

    public SubjectService(SubjectRepository subjectRepository) {
        this.subjectRepository = subjectRepository;
    }

    public Page<SubjectItem> list(int page, int size, String keyword) {
        PageRequest pageable = PageRequest.of(Math.max(0, page - 1), Math.min(Math.max(1, size), 200),
                Sort.by(Sort.Direction.ASC, "name"));
        if (keyword == null || keyword.isBlank()) {
            return subjectRepository.findAll(pageable);
        }
        return subjectRepository.findByNameContainingIgnoreCase(keyword.trim(), pageable);
    }

    /** 注册页 / 建号页用：科目库里启用的科目名（按名称排序） */
    public List<String> enabledNames() {
        List<String> names = new ArrayList<>();
        for (SubjectItem item : subjectRepository.findByEnabledTrueOrderByNameAsc()) {
            names.add(item.getName());
        }
        return names;
    }

    /** 校验所选科目都在科目库里（注册、管理者建号都要过这一关） */
    public void requireExist(List<String> chosen) {
        if (chosen == null || chosen.isEmpty()) {
            throw new BizException(400, "注册时至少要选一个科目（科目由管理者在「科目库」里上传）");
        }
        Set<String> known = new LinkedHashSet<>(enabledNames());
        if (known.isEmpty()) {
            throw new BizException(400, "管理者还没有上传科目库，暂时不能注册");
        }
        for (String subject : chosen) {
            if (!known.contains(subject)) {
                throw new BizException(400, "科目「" + subject + "」不在科目库里（可选：" + String.join("、", known) + "）");
            }
        }
    }

    /**
     * 学科名 → 科目库 ID（授权按 ID 走）。
     * 先精确匹配；精确匹配不到再用"互相包含"兜底，兼容「管理学」对上「管理学基础」这类写法。
     */
    public Set<Long> resolveIds(List<String> names) {
        Set<Long> ids = new LinkedHashSet<>();
        if (names == null || names.isEmpty()) {
            return ids;
        }
        List<SubjectItem> all = subjectRepository.findByOrderByNameAsc();
        for (String raw : names) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String wanted = raw.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
            boolean matched = false;
            for (SubjectItem item : all) {
                String name = item.getName() == null ? "" : item.getName().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
                if (name.equals(wanted)) {
                    ids.add(item.getId());
                    matched = true;
                }
            }
            if (matched) {
                continue;
            }
            for (SubjectItem item : all) {
                String name = item.getName() == null ? "" : item.getName().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
                if (!name.isEmpty() && (wanted.contains(name) || name.contains(wanted))) {
                    ids.add(item.getId());
                }
            }
        }
        return ids;
    }

    @Transactional
    public SubjectItem create(String name, String remark, Boolean enabled) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new BizException(400, "科目名称要填");
        }
        if (subjectRepository.existsByName(n)) {
            throw new BizException(400, "科目库里已经有「" + n + "」了");
        }
        SubjectItem item = new SubjectItem();
        item.setName(n);
        item.setRemark(remark == null ? null : remark.trim());
        item.setEnabled(enabled == null ? Boolean.TRUE : enabled);
        return subjectRepository.save(item);
    }

    @Transactional
    public SubjectItem update(Long id, String name, String remark, Boolean enabled) {
        SubjectItem item = subjectRepository.findById(id)
                .orElseThrow(() -> new BizException(404, "科目不存在：" + id));
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new BizException(400, "科目名称要填");
        }
        if (!n.equals(item.getName()) && subjectRepository.existsByName(n)) {
            throw new BizException(400, "科目库里已经有「" + n + "」了");
        }
        item.setName(n);
        item.setRemark(remark == null ? null : remark.trim());
        if (enabled != null) {
            item.setEnabled(enabled);
        }
        item.setUpdatedAt(LocalDateTime.now());
        return subjectRepository.save(item);
    }

    @Transactional
    public void delete(Long id) {
        subjectRepository.deleteById(id);
    }

    /** 一键上传科目库：认「科目名称 / 学科 / 科目」表头，没表头就取第一列 */
    @Transactional
    public ImportResult importWorkbook(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new BizException(400, "请上传科目库表格（xlsx / xls）");
        }
        int created = 0;
        int skipped = 0;
        List<String> errors = new ArrayList<>();
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            Sheet sheet = workbook.getSheetAt(0);
            DataFormatter formatter = new DataFormatter();
            int nameColumn = -1;
            int remarkColumn = -1;
            int startRow = 0;
            for (int i = 0; i <= Math.min(5, sheet.getLastRowNum()); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                for (Cell cell : row) {
                    String text = formatter.formatCellValue(cell).replaceAll("\\s+", "");
                    if (text.contains("科目") || text.contains("学科")) {
                        if (nameColumn < 0) {
                            nameColumn = cell.getColumnIndex();
                        }
                    } else if (text.contains("备注") || text.contains("说明")) {
                        remarkColumn = cell.getColumnIndex();
                    }
                }
                if (nameColumn >= 0) {
                    startRow = i + 1;
                    break;
                }
            }
            if (nameColumn < 0) {
                nameColumn = 0;
                startRow = 0;
            }
            for (int i = startRow; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                Cell cell = row.getCell(nameColumn);
                String name = cell == null ? "" : formatter.formatCellValue(cell).trim();
                if (name.isEmpty()) {
                    continue;
                }
                if (subjectRepository.existsByName(name)) {
                    skipped++;
                    continue;
                }
                SubjectItem item = new SubjectItem();
                item.setName(name);
                if (remarkColumn >= 0) {
                    Cell remarkCell = row.getCell(remarkColumn);
                    item.setRemark(remarkCell == null ? null : formatter.formatCellValue(remarkCell).trim());
                }
                item.setEnabled(Boolean.TRUE);
                subjectRepository.save(item);
                created++;
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(400, "读取科目库文件失败：" + e.getMessage());
        }
        return new ImportResult(fileName, created, skipped, errors);
    }

    /** 科目库导入模板 */
    public byte[] template() {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("科目库");
            Row header = sheet.createRow(0);
            String[] headers = {"科目名称", "备注"};
            for (int i = 0; i < headers.length; i++) {
                header.createCell(i).setCellValue(headers[i]);
                sheet.setColumnWidth(i, 24 * 256);
            }
            Row sample = sheet.createRow(1);
            sample.createCell(0).setCellValue("经济学基础");
            sample.createCell(1).setCellValue("与表格文件名/工作表名里的科目关键字一致");
            workbook.write(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new BizException(500, "生成科目库模板失败：" + e.getMessage());
        }
    }

    public record ImportResult(String fileName, int created, int skipped, List<String> errors) {
    }
}
