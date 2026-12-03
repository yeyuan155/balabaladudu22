package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.domain.SubjectItem;
import com.tablehub.repo.SheetRepository;
import com.tablehub.repo.SubjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 工作表级学科授权：t_sheet_subject 把「工作表」与「科目库科目 ID」多对多关联。
 * 使用者的可见范围 = 其学科 ID 对应的那些工作表，不再按文件名模糊匹配整份文件。
 */
@Service
public class SheetSubjectService {

    private static final Logger log = LoggerFactory.getLogger(SheetSubjectService.class);

    private static final String SHEET_IDS_BY_SUBJECTS =
            "SELECT DISTINCT sheet_id FROM t_sheet_subject WHERE subject_id IN (:subjectIds)";

    private final NamedParameterJdbcTemplate jdbc;
    private final JdbcTemplate plain;
    private final SubjectRepository subjectRepository;
    private final SheetRepository sheetRepository;

    public SheetSubjectService(NamedParameterJdbcTemplate jdbc, JdbcTemplate plain,
                               SubjectRepository subjectRepository, SheetRepository sheetRepository) {
        this.jdbc = jdbc;
        this.plain = plain;
        this.subjectRepository = subjectRepository;
        this.sheetRepository = sheetRepository;
    }

    /** 这些学科能看到的工作表 ID；学科为空返回空集合 */
    public Set<Long> sheetIdsOfSubjects(Collection<Long> subjectIds) {
        if (subjectIds == null || subjectIds.isEmpty()) {
            return Set.of();
        }
        MapSqlParameterSource params = new MapSqlParameterSource("subjectIds", new LinkedHashSet<>(subjectIds));
        Set<Long> ids = new LinkedHashSet<>();
        for (Long id : jdbc.queryForList(SHEET_IDS_BY_SUBJECTS, params, Long.class)) {
            ids.add(id);
        }
        return ids;
    }

    /** 资产是否存在（用于把"表不存在"和"表不属于该文件"区分开） */
    public boolean assetExists(long assetId) {
        Integer n = plain.queryForObject("SELECT COUNT(1) FROM t_table_asset WHERE id = ?", Integer.class, assetId);
        return n != null && n > 0;
    }

    /** 工作表归属的资产 ID；不存在返回 null */
    public Long assetIdOfSheet(long sheetId) {
        List<Long> ids = plain.queryForList("SELECT asset_id FROM t_sheet WHERE id = ?", Long.class, sheetId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public Set<Long> assetIdsOfSheets(Collection<Long> sheetIds) {
        if (sheetIds == null || sheetIds.isEmpty()) {
            return Set.of();
        }
        MapSqlParameterSource params = new MapSqlParameterSource("ids", new LinkedHashSet<>(sheetIds));
        Set<Long> ids = new LinkedHashSet<>();
        for (Long id : jdbc.queryForList("SELECT DISTINCT asset_id FROM t_sheet WHERE id IN (:ids)", params, Long.class)) {
            ids.add(id);
        }
        return ids;
    }

    public Set<Long> subjectIdsOfSheet(long sheetId) {
        return new LinkedHashSet<>(plain.queryForList(
                "SELECT subject_id FROM t_sheet_subject WHERE sheet_id = ? ORDER BY subject_id", Long.class, sheetId));
    }

    public Map<Long, List<Long>> subjectIdsOfSheets(Collection<Long> sheetIds) {
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        if (sheetIds == null || sheetIds.isEmpty()) {
            return result;
        }
        MapSqlParameterSource params = new MapSqlParameterSource("ids", new LinkedHashSet<>(sheetIds));
        jdbc.query("SELECT sheet_id, subject_id FROM t_sheet_subject WHERE sheet_id IN (:ids) ORDER BY sheet_id, subject_id",
                params, rs -> {
                    result.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                });
        return result;
    }

    /** 整表覆盖：把这张工作表改成只属于这些学科（传空 = 取消全部授权，仅管理者可见） */
    @Transactional
    public void replaceSheetSubjects(long sheetId, Collection<Long> subjectIds) {
        if (assetIdOfSheet(sheetId) == null) {
            throw new BizException(404, "工作表不存在：" + sheetId);
        }
        Set<Long> wanted = new LinkedHashSet<>();
        if (subjectIds != null) {
            for (Long id : subjectIds) {
                if (id == null) {
                    continue;
                }
                if (!subjectRepository.existsById(id)) {
                    throw new BizException(400, "科目不存在：" + id);
                }
                wanted.add(id);
            }
        }
        plain.update("DELETE FROM t_sheet_subject WHERE sheet_id = ?", sheetId);
        insertLinks(sheetId, wanted);
    }

    /** 一张表的全部工作表及其学科（管理者界面用） */
    public List<SheetSubjects> ofAsset(long assetId) {
        List<SheetSubjects> list = new ArrayList<>();
        for (var sheet : sheetRepository.findByAssetIdOrderBySheetIndexAsc(assetId)) {
            Set<Long> ids = subjectIdsOfSheet(sheet.getId());
            list.add(new SheetSubjects(sheet.getId(), sheet.getSheetName(), new ArrayList<>(ids), namesOf(ids)));
        }
        return list;
    }

    public Map<Long, String> namesOf(Collection<Long> subjectIds) {
        Map<Long, String> names = new LinkedHashMap<>();
        if (subjectIds == null || subjectIds.isEmpty()) {
            return names;
        }
        MapSqlParameterSource params = new MapSqlParameterSource("ids", new LinkedHashSet<>(subjectIds));
        jdbc.query("SELECT id, name FROM t_subject WHERE id IN (:ids)", params, rs -> {
            names.put(rs.getLong(1), rs.getString(2));
        });
        return names;
    }

    /**
     * 入库/重新解析后自动打学科标：先按工作表名匹配科目名，工作表名匹不上再按文件名匹配。
     * 匹配是"科目名出现在名称里"，与旧逻辑等价，只是把粒度从整份文件下沉到工作表。
     */
    @Transactional
    public void autoAssignAsset(long assetId) {
        String assetName;
        try {
            assetName = plain.queryForObject("SELECT name FROM t_table_asset WHERE id = ?", String.class, assetId);
        } catch (Exception e) {
            return;
        }
        List<SubjectItem> subjects = subjectRepository.findByOrderByNameAsc();
        if (subjects.isEmpty()) {
            return;
        }
        String assetLc = normalize(assetName);
        for (var sheet : sheetRepository.findByAssetIdOrderBySheetIndexAsc(assetId)) {
            String sheetLc = normalize(sheet.getSheetName());
            List<Long> bySheet = match(subjects, sheetLc);
            List<Long> chosen = bySheet.isEmpty() ? match(subjects, assetLc) : bySheet;
            plain.update("DELETE FROM t_sheet_subject WHERE sheet_id = ?", sheet.getId());
            insertLinks(sheet.getId(), chosen);
        }
    }

    /** 给历史数据补标：只处理还没有任何学科关联的工作表，可重复执行 */
    @Transactional
    public int backfill() {
        List<Map<String, Object>> rows = plain.queryForList(
                "SELECT s.id, s.sheet_name, a.name AS asset_name FROM t_sheet s"
                        + " JOIN t_table_asset a ON s.asset_id = a.id"
                        + " WHERE a.status = 'READY'"
                        + " AND NOT EXISTS (SELECT 1 FROM t_sheet_subject ss WHERE ss.sheet_id = s.id)");
        if (rows.isEmpty()) {
            return 0;
        }
        List<SubjectItem> subjects = subjectRepository.findByOrderByNameAsc();
        if (subjects.isEmpty()) {
            return 0;
        }
        int linked = 0;
        for (Map<String, Object> row : rows) {
            long sheetId = ((Number) row.get("ID")).longValue();
            String sheetName = row.get("SHEET_NAME") == null ? "" : String.valueOf(row.get("SHEET_NAME"));
            String assetName = row.get("ASSET_NAME") == null ? "" : String.valueOf(row.get("ASSET_NAME"));
            List<Long> bySheet = match(subjects, normalize(sheetName));
            List<Long> chosen = bySheet.isEmpty() ? match(subjects, normalize(assetName)) : bySheet;
            if (!chosen.isEmpty()) {
                insertLinks(sheetId, chosen);
                linked++;
            }
        }
        log.info("工作表学科补标完成：{} / {} 张", linked, rows.size());
        return linked;
    }

    private List<Long> match(List<SubjectItem> subjects, String text) {
        List<Long> ids = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return ids;
        }
        for (SubjectItem subject : subjects) {
            String name = normalize(subject.getName());
            if (!name.isEmpty() && text.contains(name)) {
                ids.add(subject.getId());
            }
        }
        return ids;
    }

    private void insertLinks(long sheetId, Collection<Long> subjectIds) {
        if (subjectIds == null || subjectIds.isEmpty()) {
            return;
        }
        for (Long subjectId : new LinkedHashSet<>(subjectIds)) {
            try {
                plain.update("INSERT INTO t_sheet_subject (sheet_id, subject_id, created_at) VALUES (?, ?, ?)",
                        sheetId, subjectId, java.time.LocalDateTime.now());
            } catch (Exception e) {
                // 唯一键冲突：已有关联，忽略
            }
        }
    }

    private String normalize(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    public record SheetSubjects(Long sheetId, String sheetName, List<Long> subjectIds, Map<Long, String> subjectNames) {
    }
}
