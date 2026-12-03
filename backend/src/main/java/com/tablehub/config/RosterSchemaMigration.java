package com.tablehub.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 老库升级：把信息库的 phone 列改名为 student_no（"手机号 → 学号"）。
 *
 * schema-h2.sql 对已存在的表不会重建，所以这里在启动时做一次幂等迁移：
 * 只有在 student_no 不存在、而 phone 存在时才改名；索引随后补建。
 * 数据原样保留——原来登记的号码照样当作学号。
 */
@Component
public class RosterSchemaMigration {

    private static final Logger log = LoggerFactory.getLogger(RosterSchemaMigration.class);

    private final JdbcTemplate jdbcTemplate;

    public RosterSchemaMigration(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void migrate() {
        try {
            if (hasColumn("STUDENT_NO")) {
                ensureIndex();
                ensureLoginColumns();
                return;
            }
            if (hasColumn("PHONE")) {
                jdbcTemplate.execute("ALTER TABLE t_roster ALTER COLUMN phone RENAME TO student_no");
                log.info("信息库字段已由 phone 更名为 student_no（手机号 → 学号），原数据保留");
            } else {
                log.warn("信息库里既没有 student_no 也没有 phone 列，跳过迁移");
                return;
            }
            ensureIndex();
            ensureLoginColumns();
        } catch (Exception e) {
            log.warn("信息库字段迁移失败：{}", e.getMessage());
        }
    }

    /** 学生身份校验需要的列：老库没有就补上（幂等） */
    private void ensureLoginColumns() {
        addColumnIfMissing("password_hash", "VARCHAR(255)");
        addColumnIfMissing("activation_hash", "VARCHAR(255)");
        addColumnIfMissing("activation_expires_at", "TIMESTAMP");
        addColumnIfMissing("activated_at", "TIMESTAMP");
    }

    private void addColumnIfMissing(String column, String type) {
        if (hasColumn(column.toUpperCase())) {
            return;
        }
        try {
            jdbcTemplate.execute("ALTER TABLE t_roster ADD COLUMN IF NOT EXISTS " + column + " " + type);
            log.info("信息库已补充列 {}", column);
        } catch (Exception e) {
            log.warn("补充列 {} 失败：{}", column, e.getMessage());
        }
    }

    private boolean hasColumn(String column) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE LOWER(TABLE_NAME) = 't_roster'"
                        + " AND UPPER(COLUMN_NAME) = ?",
                Integer.class, column);
        return count != null && count > 0;
    }

    private void ensureIndex() {
        try {
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_roster_student_no ON t_roster (student_no)");
        } catch (Exception e) {
            log.warn("补建学号索引失败：{}", e.getMessage());
        }
    }
}
