package com.tablehub.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 老库就地升级：
 * 1) t_table_row.row_text / row_text_lc 从 CLOB 改成 VARCHAR(4000)（检索只用这两列过滤，
 *    CLOB 走外部存储页，65k 行一次 LIKE 要读上万页；改成行内 VARCHAR 后同一查询快一倍以上）。
 * 2) 补 username / student_no 唯一索引，防止并发重复建号（曾出现过同一学号两条账号）。
 *
 * 只在 H2 上自动执行；MySQL 部署请执行 sql/migrate-20261203.sql。
 * 所有步骤都幂等，可反复启动。
 */
@Component
@Order(0)
public class SchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigration.class);

    private final JdbcTemplate jdbc;

    public SchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean h2;
        try {
            jdbc.queryForObject("SELECT H2VERSION()", String.class);
            h2 = true;
        } catch (Exception e) {
            h2 = false;
        }
        if (!h2) {
            // MySQL：结构变更交给 sql/migrate-*.sql，由运维在低峰期执行
            return;
        }
        widen("t_table_row", "row_text");
        widen("t_table_row", "row_text_lc");
        uniqueIndex("uk_app_user_username", "t_app_user", "username");
        uniqueIndex("uk_roster_student_no", "t_roster", "student_no");
    }

    private void widen(String table, String column) {
        try {
            List<String> types = jdbc.queryForList(
                    "SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS WHERE LOWER(TABLE_NAME) = ? AND LOWER(COLUMN_NAME) = ?",
                    String.class, table.toLowerCase(), column.toLowerCase());
            if (types.isEmpty()) {
                return;
            }
            String type = types.get(0) == null ? "" : types.get(0).toUpperCase();
            if (type.contains("CHARACTER LARGE OBJECT") || type.contains("CLOB") || type.contains("TEXT")) {
                jdbc.execute("ALTER TABLE " + table + " ALTER COLUMN " + column + " SET DATA TYPE VARCHAR(4000)");
                log.info("已把 {}.{} 从 {} 改为 VARCHAR(4000)", table, column, type);
            }
        } catch (Exception e) {
            log.warn("升级 {}.{} 失败（继续启动）：{}", table, column, e.getMessage());
        }
    }

    private void uniqueIndex(String name, String table, String column) {
        try {
            Integer dup = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM (SELECT " + column + " FROM " + table
                            + " GROUP BY " + column + " HAVING COUNT(*) > 1) t", Integer.class);
            if (dup != null && dup > 0) {
                log.warn("{} 存在 {} 组重复值，暂不建唯一索引；请先在管理界面合并重复账号", table, dup);
                return;
            }
            jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS " + name + " ON " + table + "(" + column + ")");
        } catch (Exception e) {
            log.warn("为 {}.{} 建唯一索引失败（继续启动）：{}", table, column, e.getMessage());
        }
    }
}
