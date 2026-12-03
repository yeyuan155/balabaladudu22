package com.tablehub.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tablehub.common.BizException;
import com.tablehub.config.AppProperties;
import com.tablehub.domain.ColumnMeta;
import com.tablehub.domain.SearchLog;
import com.tablehub.dto.MultiSearchResponse;
import com.tablehub.dto.SearchGroup;
import com.tablehub.dto.SearchHit;
import com.tablehub.dto.SearchResponse;
import com.tablehub.dto.SheetMetaView;
import com.tablehub.repo.ColumnRepository;
import com.tablehub.repo.SearchLogRepository;
import com.tablehub.util.TextUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 检索核心：SQL 粗筛（整行文本 LIKE，多关键词 AND） + 应用层打分排序。
 * 打分只影响排序，不影响命中与否，便于后续平滑替换成 FULLTEXT / Elasticsearch。
 */
@Service
public class SearchService {

    private static final Logger log = LoggerFactory.getLogger(SearchService.class);
    private static final int MAX_KEYWORDS = 6;

    private static final String FROM_JOIN = " FROM t_table_row r"
            + " JOIN t_sheet s ON r.sheet_id = s.id"
            + " JOIN t_table_asset a ON s.asset_id = a.id";

    private final EntityManager entityManager;
    private final ColumnRepository columnRepository;
    private final SearchLogRepository searchLogRepository;
    private final ObjectMapper objectMapper;
    private final AppProperties props;

    public SearchService(EntityManager entityManager,
                         ColumnRepository columnRepository,
                         SearchLogRepository searchLogRepository,
                         ObjectMapper objectMapper,
                         AppProperties props) {
        this.entityManager = entityManager;
        this.columnRepository = columnRepository;
        this.searchLogRepository = searchLogRepository;
        this.objectMapper = objectMapper;
        this.props = props;
    }

    public SearchResponse search(String q, Long assetId, Long sheetId, String tag, int page, int size, String ip) {
        return searchScoped(q, assetId, sheetId, null, tag, page, size, ip, null);
    }

    /**
     * 使用者用的普通检索：只在 allowedAssets（按科目算出来的可查表格）范围内搜。
     * allowedAssets 为 null 表示不限（管理者）。
     */
    public SearchResponse searchScopedToAssets(String q, Long assetId, Long sheetId, String tag,
                                               int page, int size, String ip, Set<Long> allowedAssets) {
        if (allowedAssets != null && assetId != null && !allowedAssets.contains(assetId)) {
            throw new BizException(403, "这张表不在你的可查科目范围里");
        }
        return searchScoped(q, assetId, sheetId, null, tag, page, size, ip, allowedAssets);
    }

    /**
     * 工作表级授权检索：使用者只能在 allowedSheets 内看数据（null = 管理者不限）。
     * 传了 assetId / sheetId 却不在授权范围内，直接 403，防止换个 id 就多读一张表。
     */
    public SearchResponse searchScopedToSheets(String q, Long assetId, Long sheetId, String tag,
                                               int page, int size, String ip,
                                               Set<Long> allowedSheets, Set<Long> allowedAssets) {
        if (allowedSheets != null) {
            if (assetId != null && (allowedAssets == null || !allowedAssets.contains(assetId))) {
                throw new BizException(403, "这张表不在你的可查科目范围里");
            }
            if (sheetId != null && !allowedSheets.contains(sheetId)) {
                throw new BizException(403, "这张工作表不在你的可查科目范围里");
            }
            if (allowedSheets.isEmpty()) {
                return new SearchResponse(q, parseKeywords(q), 0, 0, Math.max(1, page),
                        Math.min(Math.max(1, size), 50), 0, false, List.of(), List.of(), List.of());
            }
        }
        return searchScoped(q, assetId, sheetId, allowedSheets, tag, page, size, ip, allowedAssets);
    }

    /** 只在指定的工作表集合里检索，用于模板检索的表级级联收窄。 */    public SearchResponse searchInSheets(Collection<Long> sheetIds, String q, int size, String ip) {
        if (sheetIds == null || sheetIds.isEmpty()) {
            List<String> keywords = parseKeywords(q);
            return new SearchResponse(q, keywords, 0, 0, 1, size, 0, false,
                    List.of(), List.of(), List.of());
        }
        return searchScoped(q, null, null, sheetIds, null, 1, size, ip, null);
    }

    public SearchResponse searchScoped(String q, Long assetId, Long sheetId, Collection<Long> sheetIds,
                                       String tag, int page, int size, String ip,
                                       Set<Long> allowedAssets) {
        long start = System.currentTimeMillis();
        List<String> keywords = parseKeywords(q);
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 50);
        String phrase = String.join(" ", keywords);

        Map<String, Object> params = new HashMap<>();
        String where = buildWhere(keywords, assetId, sheetId, sheetIds, tag, allowedAssets, params);

        // 只扫一遍：候选上限 +1 用来判断是否触顶。没触顶时候选数就是命中总数，
        // 省掉一次全表 COUNT（这是原来 500–700ms 里最贵的一段）。
        int limit = props.getSearchCandidateLimit();
        List<Object[]> rows = selectCandidates(where, params, limit + 1);
        boolean truncated = rows.size() > limit;
        if (truncated) {
            rows = rows.subList(0, limit);
        }
        long total = truncated ? countHits(where, params) : rows.size();

        List<Candidate> candidates = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            candidates.add(toCandidate(row));
        }

        Map<Long, List<String>> columnNames = loadColumnNames(candidates);
        for (Candidate c : candidates) {
            score(c, keywords, phrase, columnNames.getOrDefault(c.sheetId, List.of()));
        }
        candidates.sort(Comparator.comparingDouble((Candidate c) -> c.score).reversed()
                .thenComparingInt(c -> c.rowNo));

        List<SearchHit> hits = candidates.stream()
                .skip((long) (p - 1) * s)
                .limit(s)
                .map(Candidate::toHit)
                .toList();

        List<SearchGroup> groups = buildGroups(candidates);

        Set<Long> hitSheetIds = hits.stream().map(h -> h.sheetId()).collect(Collectors.toSet());
        List<SheetMetaView> metas = hitSheetIds.stream()
                .map(id -> new SheetMetaView(id, hits.stream().filter(h -> h.sheetId().equals(id)).findFirst().get().assetName(),
                        hits.stream().filter(h -> h.sheetId().equals(id)).findFirst().get().sheetName(),
                        columnNames.getOrDefault(id, List.of())))
                .toList();

        long cost = System.currentTimeMillis() - start;
        writeLog(q, assetId, sheetId, tag, (int) total, cost, ip);

        return new SearchResponse(q, keywords, total, groups.size(), p, s, cost, truncated, metas, groups, hits);
    }

    /**
     * 一个搜索栏里放多个关键词：逐个查，结果按顺序返回，前端纵向排开。
     * 与批量检索的区别：这里不落文件、不导出，纯粹是"多查几次"。
     */
    public MultiSearchResponse searchMulti(List<String> queries, Long assetId, String tag, int size, String ip) {
        return searchMulti(queries, assetId, tag, size, ip, null);
    }

    /** 使用者版：每个关键词都只在 allowedAssets 内检索。 */
    public MultiSearchResponse searchMulti(List<String> queries, Long assetId, String tag, int size, String ip,
                                           Set<Long> allowedAssets) {
        long start = System.currentTimeMillis();
        List<SearchResponse> items = new ArrayList<>(queries.size());
        long total = 0;
        for (String query : queries) {
            SearchResponse response = searchScopedToAssets(query, assetId, null, tag, 1, size, ip, allowedAssets);
            items.add(response);
            total += response.totalHits();
        }
        return new MultiSearchResponse(queries.size(), total, System.currentTimeMillis() - start, items);
    }

    /** 使用者版（工作表级）：每个关键词都只在 allowedSheets 内检索。 */
    public MultiSearchResponse searchMultiScopedToSheets(List<String> queries, Long assetId, String tag, int size,
                                                         String ip, Set<Long> allowedSheets, Set<Long> allowedAssets) {
        long start = System.currentTimeMillis();
        List<SearchResponse> items = new ArrayList<>(queries.size());
        long total = 0;
        for (String query : queries) {
            SearchResponse response = searchScopedToSheets(query, assetId, null, tag, 1, size, ip,
                    allowedSheets, allowedAssets);
            items.add(response);
            total += response.totalHits();
        }
        return new MultiSearchResponse(queries.size(), total, System.currentTimeMillis() - start, items);
    }

    /** 把文本框内容切成多个查询：换行或 | 分隔，去重、限 20 条。 */
    public List<String> splitQueries(String text) {
        if (text == null || text.isBlank()) {
            throw new BizException(400, "请输入关键词");
        }
        List<String> queries = new ArrayList<>();
        for (String part : text.replace("\r\n", "\n").replace('\r', '\n').split("[\\n|]+")) {
            String value = part.replace("\uFEFF", "").trim();
            if (value.isEmpty()) {
                continue;
            }
            if (!queries.contains(value)) {
                queries.add(value);
            }
            if (queries.size() > 20) {
                throw new BizException(400, "一次最多 20 个关键词，请拆分后再查");
            }
        }
        if (queries.isEmpty()) {
            throw new BizException(400, "请输入关键词");
        }
        return queries;
    }

    private String buildWhere(List<String> keywords, Long assetId, Long sheetId, Collection<Long> sheetIds,
                              String tag, Set<Long> allowedAssets, Map<String, Object> params) {
        StringBuilder where = new StringBuilder();
        for (int i = 0; i < keywords.size(); i++) {
            where.append(" AND r.row_text_lc LIKE :kw").append(i);
            params.put("kw" + i, "%" + keywords.get(i) + "%");
        }
        if (allowedAssets != null) {
            if (allowedAssets.isEmpty()) {
                // 没有可查科目对应的表：直接给一个永远不成立的条件
                where.append(" AND a.id = -1");
            } else {
                where.append(" AND a.id IN (:allowedAssets)");
                params.put("allowedAssets", allowedAssets);
            }
        }
        if (assetId != null) {
            where.append(" AND a.id = :assetId");
            params.put("assetId", assetId);
        }
        if (sheetId != null) {
            where.append(" AND s.id = :sheetId");
            params.put("sheetId", sheetId);
        }
        if (sheetIds != null) {
            where.append(" AND s.id IN (:sheetIds)");
            params.put("sheetIds", sheetIds);
        }
        if (tag != null && !tag.isBlank()) {
            where.append(" AND LOWER(COALESCE(a.tags, '')) LIKE :tag");
            params.put("tag", "%" + tag.trim().toLowerCase(Locale.ROOT) + "%");
        }
        return where.toString();
    }

    private long countHits(String where, Map<String, Object> params) {
        Query query = entityManager.createNativeQuery("SELECT COUNT(*)" + FROM_JOIN + " WHERE 1=1" + where);
        params.forEach(query::setParameter);
        Object single = query.getSingleResult();
        return single == null ? 0 : ((Number) single).longValue();
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> selectCandidates(String where, Map<String, Object> params, int max) {
        Query query = entityManager.createNativeQuery(
                "SELECT r.id, r.row_no, r.cells_json, r.is_header, s.id, s.sheet_name, a.id, a.name"
                        + FROM_JOIN + " WHERE 1=1" + where + " ORDER BY r.id");
        params.forEach(query::setParameter);
        query.setMaxResults(max);
        return query.getResultList();
    }

    private Candidate toCandidate(Object[] row) {
        Candidate c = new Candidate();
        c.rowId = ((Number) row[0]).longValue();
        c.rowNo = row[1] == null ? 0 : ((Number) row[1]).intValue();
        c.sheetId = ((Number) row[4]).longValue();
        c.sheetName = row[5] == null ? "" : (String) row[5];
        c.assetId = ((Number) row[6]).longValue();
        c.assetName = row[7] == null ? "" : (String) row[7];
        c.header = toBoolean(row[3]);
        c.cells = parseCells(readText(row[2]));
        c.rowText = String.join(" ", c.cells);
        return c;
    }

    /** H2 的 CLOB / MySQL 的 LONGTEXT 在原生查询里类型不一致，统一转成字符串。 */
    private String readText(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof java.sql.Clob clob) {
            try {
                return clob.getSubString(1, (int) clob.length());
            } catch (Exception e) {
                return "";
            }
        }
        if (value instanceof byte[] bytes) {
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        }
        return value.toString();
    }

    private boolean toBoolean(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.intValue() == 1;
        }
        return false;
    }

    private Map<Long, List<String>> loadColumnNames(List<Candidate> candidates) {
        Map<Long, List<String>> result = new HashMap<>();
        if (candidates.isEmpty()) {
            return result;
        }
        Set<Long> sheetIds = candidates.stream().map(c -> c.sheetId).collect(Collectors.toSet());
        for (ColumnMeta column : columnRepository.findBySheetIdInOrderBySheetIdAscColIndexAsc(sheetIds)) {
            result.computeIfAbsent(column.getSheetId(), k -> new ArrayList<>()).add(column.getColName());
        }
        return result;
    }

    private void score(Candidate c, List<String> keywords, String phrase, List<String> columns) {
        String text = c.rowText.toLowerCase(Locale.ROOT);
        double score = 1.0;
        for (String kw : keywords) {
            score += 0.5 * Math.min(countOccurrences(text, kw), 4);
            for (int i = 0; i < c.cells.size(); i++) {
                String cell = c.cells.get(i) == null ? "" : c.cells.get(i).trim().toLowerCase(Locale.ROOT);
                if (cell.isEmpty()) {
                    continue;
                }
                if (cell.equals(kw)) {
                    score += 2.0;
                    addColumn(c.hitColumns, columns, i);
                } else if (cell.contains(kw)) {
                    score += 0.8;
                    addColumn(c.hitColumns, columns, i);
                }
            }
        }
        if (keywords.size() > 1 && text.contains(phrase)) {
            score += 1.5;
        }
        if (c.assetName.toLowerCase(Locale.ROOT).contains(phrase)
                || c.sheetName.toLowerCase(Locale.ROOT).contains(phrase)) {
            score += 1.0;
        }
        if (c.header) {
            score *= 0.7;
        }
        c.score = score;
    }

    private void addColumn(List<String> hitColumns, List<String> columns, int index) {
        String name = index < columns.size() ? columns.get(index) : "第" + (index + 1) + "列";
        if (!hitColumns.contains(name)) {
            hitColumns.add(name);
        }
    }

    private List<SearchGroup> buildGroups(List<Candidate> candidates) {
        Map<String, GroupAcc> acc = new LinkedHashMap<>();
        for (Candidate c : candidates) {
            String key = c.assetId + "_" + c.sheetId;
            GroupAcc g = acc.computeIfAbsent(key, k -> new GroupAcc(c.assetId, c.assetName, c.sheetId, c.sheetName));
            g.hitCount++;
            g.bestScore = Math.max(g.bestScore, c.score);
            for (String column : c.hitColumns) {
                if (!g.hitColumns.contains(column)) {
                    g.hitColumns.add(column);
                }
            }
        }
        return acc.values().stream()
                .sorted(Comparator.comparingInt((GroupAcc g) -> g.hitCount).reversed()
                        .thenComparingDouble(g -> -g.bestScore))
                .map(GroupAcc::toView)
                .toList();
    }

    private int countOccurrences(String text, String kw) {
        if (kw.isEmpty() || text.isEmpty()) {
            return 0;
        }
        int count = 0;
        int from = 0;
        while (true) {
            int idx = text.indexOf(kw, from);
            if (idx < 0) {
                break;
            }
            count++;
            from = idx + kw.length();
        }
        return count;
    }

    private List<String> parseKeywords(String q) {
        if (q == null || q.isBlank()) {
            throw new BizException(400, "请输入搜索关键词");
        }
        List<String> keywords = new ArrayList<>();
        for (String raw : q.trim().split("\\s+")) {
            String clean = TextUtil.stripWildcards(raw).trim().toLowerCase(Locale.ROOT);
            if (!clean.isEmpty() && !keywords.contains(clean)) {
                keywords.add(clean);
            }
            if (keywords.size() >= MAX_KEYWORDS) {
                break;
            }
        }
        if (keywords.isEmpty()) {
            throw new BizException(400, "关键词不能只包含 % 或 _ 这类通配符");
        }
        return keywords;
    }

    private List<String> parseCells(Object json) {
        if (json == null) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json.toString(), new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of(json.toString());
        }
    }

    private void writeLog(String q, Long assetId, Long sheetId, String tag, int total, long cost, String ip) {
        try {
            SearchLog logEntry = new SearchLog();
            logEntry.setKeyword(q != null && q.length() > 200 ? q.substring(0, 200) : q);
            logEntry.setFilters("assetId=" + assetId + ",sheetId=" + sheetId + ",tag=" + tag);
            logEntry.setResultCount(total);
            logEntry.setLatencyMs((int) cost);
            logEntry.setIp(ip);
            searchLogRepository.save(logEntry);
        } catch (Exception e) {
            log.warn("write search log failed: {}", e.getMessage());
        }
    }

    private static class Candidate {
        long rowId;
        int rowNo;
        long sheetId;
        String sheetName;
        long assetId;
        String assetName;
        boolean header;
        List<String> cells;
        String rowText;
        List<String> hitColumns = new ArrayList<>();
        double score;

        SearchHit toHit() {
            return new SearchHit(rowId, assetId, assetName, sheetId, sheetName, rowNo, header, cells, hitColumns, score);
        }
    }

    private static class GroupAcc {
        final long assetId;
        final String assetName;
        final long sheetId;
        final String sheetName;
        int hitCount;
        double bestScore = -1;
        final List<String> hitColumns = new ArrayList<>();

        GroupAcc(long assetId, String assetName, long sheetId, String sheetName) {
            this.assetId = assetId;
            this.assetName = assetName;
            this.sheetId = sheetId;
            this.sheetName = sheetName;
        }

        SearchGroup toView() {
            return new SearchGroup(assetId, assetName, sheetId, sheetName, hitCount, bestScore, hitColumns);
        }
    }
}
