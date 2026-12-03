package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.domain.AppUser;
import com.tablehub.domain.ColumnMeta;
import com.tablehub.domain.TableRow;
import com.tablehub.dto.SearchGroup;
import com.tablehub.dto.SearchHit;
import com.tablehub.dto.SearchResponse;
import com.tablehub.dto.SheetBlock;
import com.tablehub.dto.SheetBrief;
import com.tablehub.dto.SheetMetaView;
import com.tablehub.dto.TemplateAnswerResponse;
import com.tablehub.dto.TemplateHitRow;
import com.tablehub.dto.TemplateQuestionView;
import com.tablehub.dto.TemplateSearchResponse;
import com.tablehub.dto.TemplateStepView;
import com.tablehub.dto.TemplateTableView;
import com.tablehub.repo.ColumnRepository;
import com.tablehub.repo.RowRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模板检索：按老师给的模板文本去找题，并且**小表级级联收窄**。
 *
 * <pre>
 * 正确完整的科目名称：经济学基础
 * 1题：边际理论能
 * 2题：要素市场的
 * </pre>
 *
 * 规则（按用户确认的口径）：
 * 1. "科目名称：xxx" 只按 文件名 / 工作表名 定位，不查表内内容；
 *    - 文件名命中 → 定位到整份文件（该文件全部工作表都进入检索范围）；
 *    - 工作表名命中 → 只定位到该 sheet。
 * 2. "N题：xxx" 依次检索，最小检索单位是**小表格**（工作表里连续非空行切成的一块）：
 *    后一题只在上一题命中的小表格里搜，最终收敛到一张小表格；
 *    某题 0 命中时检索范围保持不变，避免一题落空导致后面全断。
 * 3. 其余说明性文字（"填写模板！"、字数要求等）忽略。
 */
@Service
public class TemplateSearchService {

    private static final int MAX_QUESTIONS = 50;
    private static final int MAX_TARGETS = 10;
    private static final int HITS_PER_QUESTION = 5;
    private static final int MAX_ROWS = 200;
    /** 收窄阶段每个关键词最多取回多少命中行：要按小表统计，取少了会漏块 */
    private static final int BLOCK_SCAN_LIMIT = 300;
    private static final int MAX_SCAN_ROWS = 4000;
    /** 跨表兜底：本科目全部工作表里最多取回多少命中行、最多试多少个候选 */
    private static final int CROSS_SCAN_LIMIT = 80;
    private static final int CROSS_CANDIDATES = 25;
    private static final Pattern SUBJECT = Pattern.compile("科目名称\\s*[：:]\\s*(\\S.*)");
    private static final Pattern QUESTION = Pattern.compile("^\\s*(?:第)?(\\d+)\\s*题\\s*[：:]\\s*(\\S.*)");

    private static final String ASSET_SQL = "SELECT a.id, a.name FROM t_table_asset a"
            + " WHERE a.status = 'READY' AND LOWER(a.name) LIKE :kw ORDER BY a.id";
    private static final String SHEET_SQL = "SELECT s.id, s.sheet_name, a.id, a.name"
            + " FROM t_sheet s JOIN t_table_asset a ON s.asset_id = a.id"
            + " WHERE a.status = 'READY' AND LOWER(COALESCE(s.sheet_name, '')) LIKE :kw"
            + " AND NOT (LOWER(a.name) LIKE :kw) ORDER BY a.id, s.sheet_index";
    private static final String SHEET_IDS_OF_ASSET = "SELECT s.id FROM t_sheet s WHERE s.asset_id = :assetId"
            + " ORDER BY s.sheet_index";
    private static final String SHEET_BRIEF_SQL = "SELECT s.id, s.sheet_name, s.sheet_index, s.row_count, s.col_count,"
            + " s.asset_id, a.name,"
            + " (SELECT COUNT(*) FROM t_sheet s2 WHERE s2.asset_id = s.asset_id)"
            + " FROM t_sheet s JOIN t_table_asset a ON s.asset_id = a.id"
            + " WHERE s.id IN (:ids) ORDER BY s.asset_id, s.sheet_index";

    private final EntityManager entityManager;
    private final SearchService searchService;
    private final ColumnRepository columnRepository;
    private final RowRepository rowRepository;
    private final ObjectMapper objectMapper;
    private final AuthService authService;

    public TemplateSearchService(EntityManager entityManager, SearchService searchService,
                                 ColumnRepository columnRepository, RowRepository rowRepository,
                                 ObjectMapper objectMapper, AuthService authService) {
        this.entityManager = entityManager;
        this.searchService = searchService;
        this.columnRepository = columnRepository;
        this.rowRepository = rowRepository;
        this.objectMapper = objectMapper;
        this.authService = authService;
    }

    public TemplateSearchResponse run(String text, String ip, AppUser user) {
        long start = System.currentTimeMillis();
        Parsed parsed = parse(text);
        if (!authService.subjectAllowed(user, parsed.subject)) {
            throw new BizException(403, "你只能查询所选学科的表格（当前："
                    + String.join("、", authService.subjectsOf(user)) + "）");
        }
        List<TemplateTableView> targets = locate(parsed.subject);
        Set<Long> allowedAssets = authService.allowedAssetIds(user);
        if (allowedAssets != null) {
            List<TemplateTableView> filtered = new ArrayList<>();
            for (TemplateTableView target : targets) {
                if (allowedAssets.contains(target.assetId())) {
                    filtered.add(target);
                }
            }
            targets = filtered;
        }
        if (targets.isEmpty()) {
            return new TemplateSearchResponse(parsed.subject, List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), null, null, System.currentTimeMillis() - start,
                    "没有文件名或工作表名包含「" + parsed.subject + "」的已入库表格，请先在「表格库」上传该科目的表");
        }
        boolean truncated = targets.size() > MAX_TARGETS;
        if (truncated) {
            targets = targets.subList(0, MAX_TARGETS);
        }

        // 初始检索范围：文件名命中的整份文件（展开成它的全部 sheet） + 仅表名命中的 sheet
        // 使用者只保留授权到学科的工作表，未授权的工作表即使文件名命中也不进范围
        Set<Long> allowedSheets = authService.allowedSheetIds(user);
        Set<Long> scopeSheets = new LinkedHashSet<>();
        for (TemplateTableView target : targets) {
            Collection<Long> candidate = target.sheetId() != null
                    ? List.of(target.sheetId())
                    : sheetIdsOfAsset(target.assetId());
            for (Long sheetId : candidate) {
                if (allowedSheets == null || allowedSheets.contains(sheetId)) {
                    scopeSheets.add(sheetId);
                }
            }
        }
        if (scopeSheets.isEmpty()) {
            return new TemplateSearchResponse(parsed.subject, List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), null, null, System.currentTimeMillis() - start,
                    "「" + parsed.subject + "」下没有授权给你的工作表，请联系管理者在表格库里设置工作表学科");
        }
        Map<Long, List<SheetBlock>> blockMap = new HashMap<>();
        Map<Long, SheetBrief> briefs = loadBriefs(scopeSheets, blockMap);
        Map<Long, List<String>> columns = loadColumns(scopeSheets);

        // 最小检索单位：小表格。初始范围 = 名称命中的文件 / 工作表里的全部小表
        Set<BlockKey> blockScope = new LinkedHashSet<>();
        for (SheetBrief brief : briefs.values()) {
            for (SheetBlock block : brief.blocks()) {
                blockScope.add(new BlockKey(brief.sheetId(), block.no()));
            }
        }
        int initialScope = blockScope.size();

        List<TemplateQuestionView> questions = new ArrayList<>();
        List<TemplateStepView> steps = new ArrayList<>();
        List<TemplateHitRow> hitRows = new ArrayList<>();

        for (Question q : parsed.questions) {
            int scopeBefore = blockScope.size();
            Set<Long> sheets = new LinkedHashSet<>();
            for (BlockKey key : blockScope) {
                sheets.add(key.sheetId());
            }
            SearchResponse response = searchService.searchInSheets(sheets, q.keyword, BLOCK_SCAN_LIMIT, ip);

            // 命中行必须落在当前范围内的小表里，才算"这一步命中"
            List<SearchHit> hits = new ArrayList<>();
            Set<BlockKey> hitBlocks = new LinkedHashSet<>();
            for (SearchHit hit : response.hits()) {
                SheetBlock block = blockOf(hit.sheetId(), hit.rowNo(), blockMap);
                if (block == null) {
                    continue;
                }
                BlockKey key = new BlockKey(hit.sheetId(), block.no());
                if (!blockScope.contains(key)) {
                    continue;
                }
                hits.add(hit);
                hitBlocks.add(key);
            }

            String note;
            if (!hitBlocks.isEmpty()) {
                blockScope = hitBlocks;
                note = "收窄到 " + blockScope.size() + " 张小表：" + String.join("、", blockNames(briefs, blockScope));
            } else {
                note = "未命中，检索范围保持不变（" + blockScope.size() + " 张小表）";
            }

            int shown = Math.min(hits.size(), HITS_PER_QUESTION);
            questions.add(new TemplateQuestionView(q.no, q.keyword, hits.size(), hits.subList(0, shown)));

            for (SearchHit hit : hits) {
                if (hitRows.size() >= MAX_SCAN_ROWS) {
                    break;
                }
                SheetBrief brief = briefs.get(hit.sheetId());
                SheetBlock block = blockOf(hit.sheetId(), hit.rowNo(), blockMap);
                hitRows.add(new TemplateHitRow(q.no, q.keyword, hit.assetId(), hit.assetName(), hit.sheetId(),
                        hit.sheetName(), brief == null ? 0 : brief.sheetIndex(), hit.rowId(), hit.rowNo(),
                        hit.hitColumns(), hit.score(), hit.cells(),
                        columns.getOrDefault(hit.sheetId(), List.of()),
                        block == null ? 0 : block.no(),
                        block == null ? 0 : block.startRowNo(),
                        block == null ? 0 : block.endRowNo(),
                        block == null ? "" : block.caption()));
            }

            steps.add(new TemplateStepView(q.no, q.keyword, scopeBefore, hits.size(), blockScope.size(),
                    blockNames(briefs, blockScope), note));
        }

        // 最终只留一张小表：优先"覆盖题目最多"，其次命中最多的，再其次得分高的
        Map<BlockKey, int[]> stats = new LinkedHashMap<>();
        Map<BlockKey, Set<Integer>> questionSets = new HashMap<>();
        for (TemplateHitRow row : hitRows) {
            BlockKey key = new BlockKey(row.sheetId(), row.blockNo());
            questionSets.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(row.no());
            int[] stat = stats.computeIfAbsent(key, k -> new int[]{0, 0, 0});
            stat[1]++;
            stat[2] += (int) Math.round(row.score() * 100);
        }
        for (Map.Entry<BlockKey, int[]> entry : stats.entrySet()) {
            entry.getValue()[0] = questionSets.get(entry.getKey()).size();
        }

        BlockKey finalKey = null;
        for (BlockKey key : stats.keySet()) {
            if (finalKey == null) {
                finalKey = key;
                continue;
            }
            int[] best = stats.get(finalKey);
            int[] current = stats.get(key);
            boolean better = current[0] != best[0] ? current[0] > best[0]
                    : (current[1] != best[1] ? current[1] > best[1] : current[2] > best[2]);
            if (better) {
                finalKey = key;
            }
        }

        List<TemplateHitRow> rows = new ArrayList<>();
        SheetBlock finalBlock = null;
        Long finalSheetId = null;
        int covered = 0;
        if (finalKey != null) {
            finalSheetId = finalKey.sheetId();
            finalBlock = blockOfSheet(briefs.get(finalSheetId), finalKey.no());
            covered = questionSets.get(finalKey).size();
            for (TemplateHitRow row : hitRows) {
                if (row.sheetId() == finalKey.sheetId() && row.blockNo() == finalKey.no()) {
                    rows.add(row);
                }
            }
            rows.sort(Comparator.comparingInt(TemplateHitRow::no).thenComparingInt(TemplateHitRow::rowNo));
            if (rows.size() > MAX_ROWS) {
                rows = new ArrayList<>(rows.subList(0, MAX_ROWS));
            }
        }

        // 最终结果只给这一张小表所在的工作表，避免前端把别的表也列出来
        List<SheetBrief> sheetViews = new ArrayList<>();
        if (finalSheetId != null && briefs.containsKey(finalSheetId)) {
            sheetViews.add(briefs.get(finalSheetId));
        }

        String hint;
        if (truncated) {
            hint = "名称命中的表超过 " + MAX_TARGETS + " 个，只取了前 " + MAX_TARGETS + " 个";
        } else if (finalBlock != null && initialScope > 1) {
            hint = "检索范围已从 " + initialScope + " 张小表级联收窄到 1 张小表：" + finalBlock.caption();
        } else {
            hint = null;
        }
        if (finalKey != null && covered < parsed.questions.size()) {
            String tail = "这 " + parsed.questions.size() + " 个关键词里，没有一张小表能全部命中；最全的是表"
                    + finalKey.no() + "（命中 " + covered + " 个），换一个更独特的关键词可以继续收窄";
            hint = hint == null ? tail : hint + "；" + tail;
        }

        return new TemplateSearchResponse(parsed.subject, targets, questions, buildMetas(questions),
                sheetViews, rows, steps, finalSheetId, finalBlock,
                System.currentTimeMillis() - start, hint);
    }

    /**
     * 逐题匹配：科目 + 若干条题干，直接给每道题的答案。
     * 内部复用模板检索的级联收窄，取最终收敛到的那张小表，逐题挑得分最高的命中行，
     * 再按「答案列 → 命中列右侧第一个非空单元格」的顺序把答案提出来。
     */
    public TemplateAnswerResponse answer(String subject, List<String> stems, String ip, AppUser user) {
        long start = System.currentTimeMillis();
        String s = subject == null ? "" : subject.trim();
        if (s.isEmpty()) {
            throw new BizException(400, "请先填写科目名称");
        }
        List<String> questions = new ArrayList<>();
        if (stems != null) {
            for (String stem : stems) {
                if (stem != null && !stem.isBlank()) {
                    questions.add(stem.trim());
                }
            }
        }
        if (questions.isEmpty()) {
            throw new BizException(400, "请至少填写一道题的题干");
        }
        if (questions.size() > MAX_QUESTIONS) {
            throw new BizException(400, "一次最多 " + MAX_QUESTIONS + " 道题，当前 " + questions.size() + " 道");
        }
        StringBuilder text = new StringBuilder("科目名称：").append(s).append('\n');
        for (int i = 0; i < questions.size(); i++) {
            text.append(i + 1).append("题：").append(questions.get(i)).append('\n');
        }
        TemplateSearchResponse response = run(text.toString(), ip, user);

        // 同一道题可能命中多行（重复卷、题干列表行），按得分从高到低排，取第一行"真能拿出答案"的
        Map<Integer, List<TemplateHitRow>> candidates = new LinkedHashMap<>();
        for (TemplateHitRow row : response.rows()) {
            candidates.computeIfAbsent(row.no(), key -> new ArrayList<>()).add(row);
        }
        for (List<TemplateHitRow> list : candidates.values()) {
            list.sort(Comparator.comparingDouble(TemplateHitRow::score).reversed());
        }

        List<TemplateAnswerResponse.Item> items = new ArrayList<>();
        int missing = 0;
        for (int i = 0; i < questions.size(); i++) {
            int no = i + 1;
            String stem = questions.get(i);
            TemplateHitRow row = null;
            Extracted extracted = null;
            for (TemplateHitRow candidate : candidates.getOrDefault(no, List.of())) {
                Extracted attempt = extractAnswer(candidate, stem);
                if (attempt.answer() != null) {
                    row = candidate;
                    extracted = attempt;
                    break;
                }
            }
            // 本行拿不到答案时，去本科目全部工作表里再找一遍（命中"只有题干、没有答案"的清单行时靠这一步捡回来）
            if (row == null) {
                for (TemplateHitRow candidate : crossSheetRows(s, stem, ip, user)) {
                    Extracted attempt = extractAnswer(candidate, stem);
                    if (attempt.answer() != null) {
                        row = candidate;
                        extracted = attempt;
                        break;
                    }
                }
            }
            if (row == null || extracted == null) {
                missing++;
                items.add(new TemplateAnswerResponse.Item(no, stem, false, null, null,
                        null, null, 0, 0, List.of(), List.of(), List.of(), 0));
                continue;
            }
            items.add(new TemplateAnswerResponse.Item(no, stem, true,
                    extracted.answer(), extracted.column(), row.assetName(), row.sheetName(), row.rowNo(),
                    row.blockNo(), row.columns(), row.cells(), row.hitColumns(), row.score()));
        }

        String hint;
        if (response.tables().isEmpty()) {
            hint = "没有文件名或工作表名包含「" + s + "」的已入库表格";
        } else if (missing > 0) {
            hint = questions.size() + " 道题里有 " + missing + " 道没命中；"
                    + "换个更独特的题干片段（比如题干中间连续的一段字），或核对该科目是不是上传到了表格库";
        } else {
            hint = null;
        }

        SheetBlock block = response.finalBlock();
        SheetBrief sheet = response.sheets().isEmpty() ? null : response.sheets().get(0);
        return new TemplateAnswerResponse(s, items, response.tables().size(),
                sheet == null ? 0 : sheet.assetId(),
                sheet == null ? null : sheet.assetName(),
                sheet == null ? 0 : sheet.sheetId(),
                sheet == null ? null : sheet.sheetName(),
                block == null ? 0 : block.no(),
                block == null ? null : block.caption(),
                block == null ? 0 : block.startRowNo(),
                block == null ? 0 : block.endRowNo(),
                System.currentTimeMillis() - start, hint);
    }

    /**
     * 跨表兜底：在本科目全部已授权工作表里搜这道题，返回按得分排序的候选命中行（不受级联收窄到单张小表的限制）。
     * 用于题目散在不同小表、或命中的行只是"列了题干、没有答案"的清单行时。
     */
    private List<TemplateHitRow> crossSheetRows(String subject, String stem, String ip, AppUser user) {
        List<TemplateHitRow> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            Parsed parsed = parse("科目名称：" + subject + "\n1题：" + stem + "\n");
            if (!authService.subjectAllowed(user, parsed.subject)) {
                return result;
            }
            List<TemplateTableView> targets = locate(parsed.subject);
            Set<Long> allowedAssets = authService.allowedAssetIds(user);
            if (allowedAssets != null) {
                targets = targets.stream().filter(t -> allowedAssets.contains(t.assetId())).toList();
            }
            if (targets.isEmpty()) {
                return result;
            }
            if (targets.size() > MAX_TARGETS) {
                targets = targets.subList(0, MAX_TARGETS);
            }
            Set<Long> allowedSheets = authService.allowedSheetIds(user);
            Set<Long> sheets = new LinkedHashSet<>();
            for (TemplateTableView target : targets) {
                Collection<Long> candidate = target.sheetId() != null
                        ? List.of(target.sheetId())
                        : sheetIdsOfAsset(target.assetId());
                for (Long sheetId : candidate) {
                    if (allowedSheets == null || allowedSheets.contains(sheetId)) {
                        sheets.add(sheetId);
                    }
                }
            }
            if (sheets.isEmpty()) {
                return result;
            }
            Map<Long, List<SheetBlock>> blockMap = new HashMap<>();
            Map<Long, SheetBrief> briefs = loadBriefs(sheets, blockMap);
            Map<Long, List<String>> columns = loadColumns(sheets);
            String keyword = parsed.questions.isEmpty() ? stem : parsed.questions.get(0).keyword;
            SearchResponse response = searchService.searchInSheets(sheets, keyword, CROSS_SCAN_LIMIT, ip);

            List<TemplateHitRow> rows = new ArrayList<>();
            for (SearchHit hit : response.hits()) {
                if (!seen.add(hit.sheetId() + ":" + hit.rowNo())) {
                    continue;
                }
                SheetBrief brief = briefs.get(hit.sheetId());
                SheetBlock block = blockOf(hit.sheetId(), hit.rowNo(), blockMap);
                rows.add(new TemplateHitRow(1, keyword, hit.assetId(), hit.assetName(), hit.sheetId(),
                        hit.sheetName(), brief == null ? 0 : brief.sheetIndex(), hit.rowId(), hit.rowNo(),
                        hit.hitColumns(), hit.score(), hit.cells(),
                        columns.getOrDefault(hit.sheetId(), List.of()),
                        block == null ? 0 : block.no(),
                        block == null ? 0 : block.startRowNo(),
                        block == null ? 0 : block.endRowNo(),
                        block == null ? "" : block.caption()));
            }
            rows.sort(Comparator.comparingDouble(TemplateHitRow::score).reversed());
            return rows.size() > CROSS_CANDIDATES ? new ArrayList<>(rows.subList(0, CROSS_CANDIDATES)) : rows;
        } catch (BizException e) {
            return result;
        }
    }

    /**
     * 取答案：
     * 1. 先按题干定位它落在这一行的哪一列（同一行里并排多份卷子时，按实际命中的那一格算）；
     * 2. 取离它最近的、右侧的"答案"列；右侧没有再看左侧。列名重复（题号|题目|答案|题号|题目|答案）也能对上各自那一块；
     * 3. 没有答案列时，取命中列右侧 1~2 格内第一个非空单元格；
     * 4. 再不行取行内最后一个非命中单元格。
     */
    private Extracted extractAnswer(TemplateHitRow row, String keyword) {
        List<String> cols = row.columns() == null ? List.of() : row.columns();
        List<String> cells = row.cells() == null ? List.of() : row.cells();
        List<String> hits = row.hitColumns() == null ? List.of() : row.hitColumns();

        int hitIdx = hitIndex(cells, keyword);
        if (hitIdx < 0) {
            int rightMost = -1;
            for (String hit : hits) {
                int index = cols.indexOf(hit);
                if (index > rightMost) {
                    rightMost = index;
                }
            }
            hitIdx = rightMost;
        }

        // 命中格所在列的列名不是真表头（是标题/题目原文），说明这块没有答案列，宁可空着也不跨块乱取
        String hitColumn = hitIdx >= 0 && hitIdx < cols.size() ? cols.get(hitIdx).trim() : "";
        if (hitColumn.length() > 12 && !isQuestionColumn(hitColumn) && !isAnswerColumn(hitColumn)) {
            return new Extracted(null, null);
        }

        int answerIdx = -1;
        for (int i = Math.max(hitIdx, 0) + 1; i < cols.size(); i++) {
            if (isAnswerColumn(cols.get(i))) {
                answerIdx = i;
                break;
            }
        }
        if (answerIdx >= 0 && answerIdx < cells.size()) {
            String value = cells.get(answerIdx);
            if (value != null && !value.isBlank()) {
                return new Extracted(value.trim(), cols.get(answerIdx));
            }
        }

        if (hitIdx >= 0) {
            int end = Math.min(hitIdx + 3, cells.size());
            for (int i = hitIdx + 1; i < end; i++) {
                String value = cells.get(i);
                if (value != null && !value.isBlank()) {
                    String name = i < cols.size() ? cols.get(i) : "第" + (i + 1) + "列";
                    return new Extracted(value.trim(), name);
                }
            }
        }

        for (int i = cells.size() - 1; i >= 0; i--) {
            String value = cells.get(i);
            if (value == null || value.isBlank()) {
                continue;
            }
            String name = i < cols.size() ? cols.get(i) : "第" + (i + 1) + "列";
            if (i == hitIdx || hits.contains(name)) {
                continue;
            }
            return new Extracted(value.trim(), name);
        }
        return new Extracted(null, null);
    }

    private boolean isAnswerColumn(String name) {
        if (name == null) {
            return false;
        }
        String value = name.trim();
        return value.equals("答") || value.contains("答案");
    }

    private boolean isQuestionColumn(String name) {
        if (name == null) {
            return false;
        }
        String value = name.trim();
        return value.contains("题目") || value.contains("试题") || value.contains("题干");
    }

    /** 题干落在这一行的哪一格：按包含关系找最靠右的一格（避开标题/表头格） */
    private int hitIndex(List<String> cells, String keyword) {
        String needle = normalizeForMatch(keyword);
        if (needle.isEmpty()) {
            return -1;
        }
        int found = -1;
        for (int i = 0; i < cells.size(); i++) {
            String cell = cells.get(i);
            if (cell == null || cell.isBlank()) {
                continue;
            }
            if (normalizeForMatch(cell).contains(needle)) {
                found = i;
            }
        }
        return found;
    }

    private String normalizeForMatch(String text) {
        return text == null ? "" : text.replaceAll("[\\s\\u3000\\u00a0]+", "").toLowerCase(Locale.ROOT);
    }

    private record Extracted(String answer, String column) {
    }

    /** 解析模板文本：只认"科目名称："与"N题："两种行。 */
    public Parsed parse(String text) {
        if (text == null || text.isBlank()) {
            throw new BizException(400, "请把模板内容粘进来，至少包含“科目名称：xxx”和“1题：关键词”");
        }
        String subject = null;
        List<Question> questions = new ArrayList<>();
        for (String raw : text.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String line = raw.replace("\uFEFF", "").trim();
            if (line.isEmpty()) {
                continue;
            }
            Matcher subjectMatcher = SUBJECT.matcher(line);
            if (subject == null && subjectMatcher.find()) {
                subject = subjectMatcher.group(1).trim();
                continue;
            }
            Matcher questionMatcher = QUESTION.matcher(line);
            if (questionMatcher.find()) {
                int no;
                try {
                    no = Integer.parseInt(questionMatcher.group(1));
                } catch (NumberFormatException e) {
                    continue;
                }
                String keyword = questionMatcher.group(2).trim();
                if (!keyword.isEmpty() && keyword.length() <= 100) {
                    questions.add(new Question(no, keyword));
                }
            }
        }
        if (subject == null || subject.isEmpty()) {
            throw new BizException(400, "模板里没找到“科目名称：xxx”这一行");
        }
        if (questions.isEmpty()) {
            throw new BizException(400, "模板里没找到“1题：关键词”这样的行");
        }
        if (questions.size() > MAX_QUESTIONS) {
            throw new BizException(400, "一次最多 " + MAX_QUESTIONS + " 道题，当前 " + questions.size() + " 道");
        }
        return new Parsed(subject, questions);
    }

    /** 先按文件名定位（覆盖该文件全部 sheet），再补上仅工作表名命中的 sheet。 */
    @SuppressWarnings("unchecked")
    private List<TemplateTableView> locate(String subject) {
        String kw = "%" + subject.toLowerCase(Locale.ROOT) + "%";
        List<TemplateTableView> targets = new ArrayList<>();

        Query assetQuery = entityManager.createNativeQuery(ASSET_SQL);
        assetQuery.setParameter("kw", kw);
        assetQuery.setMaxResults(MAX_TARGETS + 1);
        for (Object[] row : (List<Object[]>) assetQuery.getResultList()) {
            targets.add(new TemplateTableView(((Number) row[0]).longValue(), (String) row[1], null, "全部工作表"));
        }

        Query sheetQuery = entityManager.createNativeQuery(SHEET_SQL);
        sheetQuery.setParameter("kw", kw);
        sheetQuery.setMaxResults(MAX_TARGETS + 1);
        for (Object[] row : (List<Object[]>) sheetQuery.getResultList()) {
            targets.add(new TemplateTableView(((Number) row[2]).longValue(), (String) row[3],
                    ((Number) row[0]).longValue(), row[1] == null ? "" : (String) row[1]));
        }
        return targets;
    }

    @SuppressWarnings("unchecked")
    private List<Long> sheetIdsOfAsset(Long assetId) {
        Query query = entityManager.createNativeQuery(SHEET_IDS_OF_ASSET);
        query.setParameter("assetId", assetId);
        List<Long> ids = new ArrayList<>();
        for (Object row : (List<Object>) query.getResultList()) {
            ids.add(((Number) row).longValue());
        }
        return ids;
    }

    @SuppressWarnings("unchecked")
    private Map<Long, SheetBrief> loadBriefs(Set<Long> sheetIds, Map<Long, List<SheetBlock>> blockMap) {
        Map<Long, SheetBrief> result = new LinkedHashMap<>();
        if (sheetIds == null || sheetIds.isEmpty()) {
            return result;
        }
        Query query = entityManager.createNativeQuery(SHEET_BRIEF_SQL);
        query.setParameter("ids", sheetIds);
        for (Object[] row : (List<Object[]>) query.getResultList()) {
            long sheetId = ((Number) row[0]).longValue();
            String sheetName = row[1] == null ? "" : (String) row[1];
            int sheetIndex = (row[2] == null ? 0 : ((Number) row[2]).intValue()) + 1; // 入库是 0 基，对外按第 N 张显示
            long rowCount = row[3] == null ? 0 : ((Number) row[3]).longValue();
            int colCount = row[4] == null ? 0 : ((Number) row[4]).intValue();
            long assetId = ((Number) row[5]).longValue();
            String assetName = row[6] == null ? "" : (String) row[6];
            long sheetCount = row[7] == null ? 0 : ((Number) row[7]).longValue();
            List<String> cols = columnRepository.findBySheetIdOrderByColIndexAsc(sheetId)
                    .stream().map(ColumnMeta::getColName).toList();
            List<SheetBlock> blocks = blocksOf(sheetId, blockMap);
            result.put(sheetId, new SheetBrief(assetId, assetName, sheetId, sheetName, sheetIndex,
                    sheetCount, rowCount, colCount, cols, blocks.size(), blocks));
        }
        return result;
    }

    /**
     * 把一张工作表切成"小表格"：连续的非空行算一块，空行是分界。
     * 一份工作表里排了很多卷子时，每条命中都能落到具体那一卷。
     */
    /** 给使用者取小表内容时校验：请求的区间必须正好是某一张小表 */
    public SheetBlock blockAt(Long sheetId, int fromRow, int toRow) {
        for (SheetBlock block : segmentBlocks(sheetId)) {
            if (block.startRowNo() == fromRow && block.endRowNo() == toRow) {
                return block;
            }
        }
        return null;
    }

    /** 这一行落在哪张小表里；使用者点「用 WPS 打开」时再按小表收口 */
    public SheetBlock blockContaining(Long sheetId, int rowNo) {
        if (rowNo <= 0) {
            return null;
        }
        for (SheetBlock block : segmentBlocks(sheetId)) {
            if (rowNo >= block.startRowNo() && rowNo <= block.endRowNo()) {
                return block;
            }
        }
        return null;
    }

    private List<SheetBlock> blocksOf(Long sheetId, Map<Long, List<SheetBlock>> blockMap) {        return blockMap.computeIfAbsent(sheetId, this::segmentBlocks);
    }

    private List<SheetBlock> segmentBlocks(Long sheetId) {
        List<TableRow> rows = rowRepository.findBySheetIdOrderByRowNoAsc(sheetId);
        List<SheetBlock> blocks = new ArrayList<>();
        int start = -1;
        int end = -1;
        int prev = -1;
        String caption = "";
        for (TableRow row : rows) {
            int rowNo = row.getRowNo() == null ? 0 : row.getRowNo();
            // 导入时空行不会入库，所以"行号断层"本身就是小表格之间的空行分界
            boolean gap = prev > 0 && rowNo > prev + 1;
            List<String> cells = parseCells(row.getCellsJson());
            boolean blank = true;
            for (String cell : cells) {
                if (cell != null && !cell.isBlank()) {
                    blank = false;
                    break;
                }
            }
            if (blank) {
                if (start > 0) {
                    blocks.add(new SheetBlock(blocks.size() + 1, start, end, end - start + 1, caption));
                    start = -1;
                }
                prev = rowNo;
                continue;
            }
            if (start > 0 && (gap || blank)) {
                blocks.add(new SheetBlock(blocks.size() + 1, start, end, end - start + 1, caption));
                start = -1;
            }
            if (start < 0) {
                start = rowNo;
                caption = firstNonBlank(cells);
            }
            end = rowNo;
            prev = rowNo;
        }
        if (start > 0) {
            blocks.add(new SheetBlock(blocks.size() + 1, start, end, end - start + 1, caption));
        }
        return blocks;
    }

    private SheetBlock blockOf(Long sheetId, int rowNo, Map<Long, List<SheetBlock>> blockMap) {
        for (SheetBlock block : blocksOf(sheetId, blockMap)) {
            if (rowNo >= block.startRowNo() && rowNo <= block.endRowNo()) {
                return block;
            }
        }
        return null;
    }

    private SheetBlock blockOfSheet(SheetBrief brief, int blockNo) {
        if (brief == null) {
            return null;
        }
        for (SheetBlock block : brief.blocks()) {
            if (block.no() == blockNo) {
                return block;
            }
        }
        return null;
    }

    private List<String> blockNames(Map<Long, SheetBrief> briefs, Set<BlockKey> keys) {
        List<String> names = new ArrayList<>();
        for (BlockKey key : keys) {
            SheetBrief brief = briefs.get(key.sheetId());
            names.add((brief == null ? "sheet#" + key.sheetId() : brief.sheetName()) + " 表" + key.no());
            if (names.size() >= 5) {
                names.add("等 " + keys.size() + " 张");
                break;
            }
        }
        return names;
    }

    private String firstNonBlank(List<String> cells) {
        for (String cell : cells) {
            if (cell != null && !cell.isBlank()) {
                String value = cell.trim().replaceAll("\\s+", " ");
                return value.length() > 40 ? value.substring(0, 40) + "…" : value;
            }
        }
        return "";
    }

    private List<String> parseCells(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of(json);
        }
    }

    private Map<Long, List<String>> loadColumns(Set<Long> sheetIds) {
        Map<Long, List<String>> result = new HashMap<>();
        if (sheetIds == null || sheetIds.isEmpty()) {
            return result;
        }
        for (ColumnMeta column : columnRepository.findBySheetIdInOrderBySheetIdAscColIndexAsc(sheetIds)) {
            result.computeIfAbsent(column.getSheetId(), key -> new ArrayList<>()).add(column.getColName());
        }
        return result;
    }

    /** 列名按"实际出现在命中里的 sheet"取，文件级定位时前端也能显示正确表头。 */
    private List<SheetMetaView> buildMetas(List<TemplateQuestionView> questions) {
        Map<Long, String[]> sheetInfo = new LinkedHashMap<>();
        for (TemplateQuestionView question : questions) {
            for (SearchHit hit : question.hits()) {
                sheetInfo.putIfAbsent(hit.sheetId(), new String[]{hit.assetName(), hit.sheetName()});
            }
        }
        if (sheetInfo.isEmpty()) {
            return List.of();
        }
        Map<Long, List<String>> columns = new HashMap<>();
        for (ColumnMeta column : columnRepository.findBySheetIdInOrderBySheetIdAscColIndexAsc(sheetInfo.keySet())) {
            columns.computeIfAbsent(column.getSheetId(), key -> new ArrayList<>()).add(column.getColName());
        }
        List<SheetMetaView> metas = new ArrayList<>(sheetInfo.size());
        sheetInfo.forEach((sheetId, info) -> metas.add(new SheetMetaView(sheetId, info[0], info[1],
                columns.getOrDefault(sheetId, List.of()))));
        return metas;
    }

    /** 小表格的唯一标识：哪张工作表里的第几块 */
    public record BlockKey(long sheetId, int no) {
    }

    public record Parsed(String subject, List<Question> questions) {
    }

    public record Question(int no, String keyword) {
    }
}
