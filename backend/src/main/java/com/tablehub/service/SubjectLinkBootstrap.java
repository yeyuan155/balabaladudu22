package com.tablehub.service;

import com.tablehub.repo.RosterRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 启动补数据（可重复执行）：
 * 1. 信息库 / 账号里只存了学科名的老记录，补出学科 ID；
 * 2. 历史工作表还没有学科关联的，按工作表名、文件名自动补标，
 *    让「工作表级授权」切换后使用者的可见范围和以前一致。
 */
@Component
public class SubjectLinkBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SubjectLinkBootstrap.class);

    private final JdbcTemplate jdbc;
    private final SubjectService subjectService;
    private final SheetSubjectService sheetSubjectService;

    public SubjectLinkBootstrap(JdbcTemplate jdbc, SubjectService subjectService,
                                SheetSubjectService sheetSubjectService) {
        this.jdbc = jdbc;
        this.subjectService = subjectService;
        this.sheetSubjectService = sheetSubjectService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int roster = backfillRoster();
            int users = backfillUsers();
            int sheets = sheetSubjectService.backfill();
            if (roster + users + sheets > 0) {
                log.info("学科 ID 迁移完成：信息库 {} 条、账号 {} 个、工作表 {} 张", roster, users, sheets);
            }
        } catch (Exception e) {
            log.error("学科 ID 迁移失败（不影响启动，可再重启一次重试）：{}", e.getMessage(), e);
        }
    }

    private int backfillRoster() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, subjects FROM t_roster WHERE subjects IS NOT NULL AND subjects <> ''"
                        + " AND (subject_ids IS NULL OR subject_ids = '')");
        int updated = 0;
        for (Map<String, Object> row : rows) {
            String subjects = String.valueOf(row.get("SUBJECTS"));
            String ids = AuthService.joinIds(subjectService.resolveIds(AuthService.parseSubjects(subjects)));
            if (ids == null) {
                continue;
            }
            jdbc.update("UPDATE t_roster SET subject_ids = ? WHERE id = ?",
                    ids, ((Number) row.get("ID")).longValue());
            updated++;
        }
        return updated;
    }

    private int backfillUsers() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, subjects FROM t_app_user WHERE role <> 'ADMIN' AND subjects IS NOT NULL"
                        + " AND (subject_ids IS NULL OR subject_ids = '')");
        int updated = 0;
        for (Map<String, Object> row : rows) {
            String ids = AuthService.joinIds(subjectService.resolveIds(
                    AuthService.parseSubjects(String.valueOf(row.get("SUBJECTS")))));
            if (ids == null) {
                continue;
            }
            jdbc.update("UPDATE t_app_user SET subject_ids = ? WHERE id = ?", ids, ((Number) row.get("ID")).longValue());
            updated++;
        }
        return updated;
    }
}
