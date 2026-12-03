-- 2026-12-03 结构变更：老部署手工执行一次（新装环境直接跑 schema-mysql.sql 即可）
-- 1) 检索列改 VARCHAR(4000)：LIKE 不再读 LONGTEXT 外部页
-- 2) 令牌版本：改密码后旧令牌失效
-- 3) 唯一索引：防止并发重复建号

ALTER TABLE t_table_row
    MODIFY COLUMN row_text    VARCHAR(4000) NULL,
    MODIFY COLUMN row_text_lc VARCHAR(4000) NULL;

ALTER TABLE t_app_user
    ADD COLUMN subject_ids   VARCHAR(1000) NULL COMMENT '学科 ID 快照',
    ADD COLUMN token_version INT NOT NULL DEFAULT 0 COMMENT '令牌版本，改密码 +1';

-- 有重复值时先清理重复账号，再执行索引（重复检查：SELECT username FROM t_app_user GROUP BY username HAVING COUNT(*)>1）
ALTER TABLE t_app_user ADD UNIQUE KEY uk_app_user_username (username);
ALTER TABLE t_roster   ADD UNIQUE KEY uk_roster_student_no (student_no);

-- 学生身份校验（学号 + 密码）：password 模式下没有 password_hash 的学生必须先激活
ALTER TABLE t_roster
    ADD COLUMN password_hash         VARCHAR(255) NULL COMMENT '学生密码哈希',
    ADD COLUMN activation_hash       VARCHAR(255) NULL COMMENT '一次性激活码哈希',
    ADD COLUMN activation_expires_at DATETIME     NULL COMMENT '激活码过期时间',
    ADD COLUMN activated_at          DATETIME     NULL COMMENT '首次激活时间';
