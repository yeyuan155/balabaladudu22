package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.domain.RosterEntry;
import com.tablehub.repo.RosterRepository;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 人员信息库：管理者的增删改查、批量导入、以及注册时的姓名/学号比对。
 */
@Service
public class RosterService {

    /** 学号：4–32 位字母、数字，允许中间带 - 或 _；纯数字的手机号式写法也能通过 */
    private static final String STUDENT_NO_PATTERN = "^[A-Za-z0-9_-]{4,32}$";

    private final RosterRepository rosterRepository;
    private final SubjectService subjectService;

    public RosterService(RosterRepository rosterRepository, SubjectService subjectService) {
        this.rosterRepository = rosterRepository;
        this.subjectService = subjectService;
    }

    /** 学科名 → 科目库 ID，和名称一起落库：授权按 ID 走，名称留作展示 */
    private void applySubjects(RosterEntry entry, String rawSubjects) {
        String normalized = normalizeSubjects(rawSubjects);
        entry.setSubjects(normalized);
        entry.setSubjectIds(AuthService.joinIds(subjectService.resolveIds(AuthService.parseSubjects(normalized))));
    }

    public Page<RosterEntry> list(int page, int size, String keyword, String subject) {
        PageRequest pageable = PageRequest.of(Math.max(0, page - 1), Math.min(Math.max(1, size), 200),
                Sort.by(Sort.Direction.DESC, "id"));
        String kw = emptyToNull(keyword);
        String sub = emptyToNull(subject);
        return rosterRepository.search(kw, sub, pageable);
    }

    /** 信息库里登记过的科目（去重），给「按科目筛选」下拉用 */
    public List<String> subjectsInUse() {
        Set<String> all = new LinkedHashSet<>();
        for (RosterEntry entry : rosterRepository.findTop200ByOrderByIdDesc()) {
            all.addAll(AuthService.parseSubjects(entry.getSubjects()));
        }
        return new ArrayList<>(all);
    }

    @Transactional
    public RosterEntry create(String name, String studentNo, String org, String subjects) {
        String n = trim(name);
        String p = trim(studentNo);
        if (n.isEmpty() || p.isEmpty()) {
            throw new BizException(400, "姓名和学号都要填");
        }
        if (!p.matches(STUDENT_NO_PATTERN)) {
            throw new BizException(400, "学号只能是 4–32 位字母、数字（可含 - 或 _）");
        }
        if (rosterRepository.existsByStudentNo(p)) {
            throw new BizException(400, "学号「" + p + "」在信息库里已经登记过了，请勿重复录入");
        }
        RosterEntry entry = new RosterEntry();
        entry.setName(n);
        entry.setStudentNo(p);
        entry.setOrg(emptyToNull(org));
        applySubjects(entry, subjects);
        return rosterRepository.save(entry);
    }

    @Transactional
    public RosterEntry update(Long id, String name, String studentNo, String org, String subjects) {
        RosterEntry entry = rosterRepository.findById(id)
                .orElseThrow(() -> new BizException(404, "信息库记录不存在：" + id));
        String n = trim(name);
        String p = trim(studentNo);
        if (n.isEmpty() || p.isEmpty()) {
            throw new BizException(400, "姓名和学号都要填");
        }
        if (!p.matches(STUDENT_NO_PATTERN)) {
            throw new BizException(400, "学号只能是 4–32 位字母、数字（可含 - 或 _）");
        }
        if (rosterRepository.existsByStudentNoAndIdNot(p, id)) {
            throw new BizException(400, "学号「" + p + "」已经被另一条记录占用，请先核对");
        }
        entry.setName(n);
        entry.setStudentNo(p);
        entry.setOrg(emptyToNull(org));
        applySubjects(entry, subjects);
        entry.setUpdatedAt(LocalDateTime.now());
        return rosterRepository.save(entry);
    }

    @Transactional
    public void delete(Long id) {
        rosterRepository.deleteById(id);
    }

    /** 姓名 + 学号是否在信息库里（注册、管理员建号都用它） */
    public RosterEntry findPair(String name, String studentNo) {
        return rosterRepository.findFirstByNameAndStudentNo(trim(name), trim(studentNo)).orElse(null);
    }

    /** 注册页用：学号（+姓名）对上信息库时，回它登记的学科 */
    public List<String> subjectsFor(String name, String studentNo) {
        String p = trim(studentNo);
        if (p.isEmpty()) {
            return List.of();
        }
        String n = trim(name);
        RosterEntry entry = n.isEmpty()
                ? rosterRepository.findFirstByStudentNo(p).orElse(null)
                : rosterRepository.findFirstByNameAndStudentNo(n, p).orElse(null);
        return entry == null ? List.of() : AuthService.parseSubjects(entry.getSubjects());
    }

    /** 信息库里出现过的全部学科，注册时作为候选 */
    public List<String> allSubjects() {
        Set<String> all = new LinkedHashSet<>();
        for (RosterEntry entry : rosterRepository.findTop200ByOrderByIdDesc()) {
            all.addAll(AuthService.parseSubjects(entry.getSubjects()));
        }
        return new ArrayList<>(all);
    }

    // ---------------------------------------------------------------- 批量导入

    /**
     * 一键上传信息库：认「姓名 / 学号 / 所属机构 / 所选科目」四列，
     * 同名同学号视为同一条记录：机构或科目有变化就用文件里的值刷新，没变化才跳过。
     * 表头还兼容旧文件的「手机号 / 电话 / 账号」写法（内容按学号处理）。
     */
    @Transactional
    public ImportResult importWorkbook(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new BizException(400, "请上传人员信息库表格（xlsx / xls / csv 另存为 xlsx）");
        }
        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<String> errors = new ArrayList<>();
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            Sheet sheet = workbook.getSheetAt(0);
            Map<String, Integer> header = new LinkedHashMap<>();
            int headerRowNo = -1;
            DataFormatter formatter = new DataFormatter();
            for (int i = 0; i <= Math.min(5, sheet.getLastRowNum()); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                Map<String, Integer> found = new LinkedHashMap<>();
                for (Cell cell : row) {
                    String text = formatter.formatCellValue(cell).replaceAll("\\s+", "");
                    if (text.contains("姓名") || text.contains("名字")) {
                        found.put("name", cell.getColumnIndex());
                    } else if (text.contains("学号") || text.contains("学籍") || text.contains("工号")
                            || text.contains("编号") || text.contains("手机") || text.contains("电话")
                            || text.contains("账号")) {
                        found.put("studentNo", cell.getColumnIndex());
                    } else if (text.contains("机构") || text.contains("单位") || text.contains("部门")
                            || text.contains("学校") || text.contains("院系")) {
                        found.put("org", cell.getColumnIndex());
                    } else if (text.contains("科目") || text.contains("学科") || text.contains("课程")) {
                        found.put("subjects", cell.getColumnIndex());
                    }
                }
                if (found.containsKey("name") && found.containsKey("studentNo")) {
                    header = found;
                    headerRowNo = i;
                    break;
                }
            }
            if (headerRowNo < 0) {
                // 没表头就按列序：姓名 / 学号 / 所属机构 / 所选科目（多科目用逗号分隔）
                header.put("name", 0);
                header.put("studentNo", 1);
                header.put("org", 2);
                header.put("subjects", 3);
                headerRowNo = -1;
            }
            for (int i = headerRowNo + 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                String name = trim(cellText(row, header.get("name"), formatter));
                String studentNo = trim(cellText(row, header.get("studentNo"), formatter));
                if (name.isEmpty() && studentNo.isEmpty()) {
                    continue;
                }
                if (name.isEmpty() || studentNo.isEmpty()) {
                    skipped++;
                    errors.add("第 " + (i + 1) + " 行：姓名或学号为空");
                    continue;
                }
                String org = trim(cellText(row, header.get("org"), formatter));
                String subjects = normalizeSubjects(cellText(row, header.get("subjects"), formatter));
                RosterEntry existing = rosterRepository.findFirstByStudentNo(studentNo).orElse(null);
                if (existing == null) {
                    RosterEntry entry = new RosterEntry();
                    entry.setName(name);
                    entry.setStudentNo(studentNo);
                    entry.setOrg(emptyToNull(org));
                    applySubjects(entry, subjects);
                    rosterRepository.save(entry);
                    created++;
                    continue;
                }
                boolean changed = false;
                if (!name.equals(existing.getName())) {
                    // 学号是唯一键：姓名以最新导入的档案为准
                    existing.setName(name);
                    changed = true;
                }
                if (!org.isEmpty() && !org.equals(existing.getOrg())) {
                    existing.setOrg(org);
                    changed = true;
                }
                if (subjects != null && !subjects.equals(existing.getSubjects())) {
                    // 只刷新档案里的科目，不改这个账号注册时自己勾的科目
                    applySubjects(existing, subjects);
                    changed = true;
                }
                if (changed) {
                    existing.setUpdatedAt(LocalDateTime.now());
                    rosterRepository.save(existing);
                    updated++;
                } else {
                    skipped++;
                }
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(400, "读取信息库文件失败：" + e.getMessage());
        }
        return new ImportResult(fileName, created, updated, skipped, errors);
    }

    /** 信息库导入模板 */
    public byte[] template() {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("信息库");
            Row headerRow = sheet.createRow(0);
            String[] headers = {"姓名", "学号", "所属机构", "所选科目（多个用逗号隔开）"};
            for (int i = 0; i < headers.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers[i]);
                sheet.setColumnWidth(i, i == 3 ? 34 * 256 : 20 * 256);
            }
            Row sample = sheet.createRow(1);
            sample.createCell(0).setCellValue("张三");
            sample.createCell(1).setCellValue("2023010101");
            sample.createCell(2).setCellValue("沈阳职业技术学院");
            sample.createCell(3).setCellValue("经济学基础,管理学");
            workbook.write(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new BizException(500, "生成模板失败：" + e.getMessage());
        }
    }

    private String cellText(Row row, Integer column, DataFormatter formatter) {
        if (column == null || row == null) {
            return "";
        }
        Cell cell = row.getCell(column);
        return cell == null ? "" : formatter.formatCellValue(cell);
    }

    private String normalizeSubjects(String raw) {
        List<String> list = AuthService.parseSubjects(raw);
        return list.isEmpty() ? null : String.join(",", list);
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private String emptyToNull(String value) {
        String v = trim(value);
        return v.isEmpty() ? null : v;
    }

    public record ImportResult(String fileName, int created, int updated, int skipped, List<String> errors) {
    }
}
