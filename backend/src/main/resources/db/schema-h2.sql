-- H2 (MODE=MySQL) 演示库建表脚本：与 schema-mysql.sql 字段保持一致
CREATE TABLE IF NOT EXISTS t_table_asset (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(255) NOT NULL,
  ext VARCHAR(16),
  file_size BIGINT,
  sha256 VARCHAR(64),
  storage_path VARCHAR(512),
  status VARCHAR(16) DEFAULT 'PARSING',
  sheet_count INT DEFAULT 0,
  row_count INT DEFAULT 0,
  tags VARCHAR(255),
  error_msg VARCHAR(1000),
  created_by VARCHAR(64),
  created_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_asset_sha256 ON t_table_asset (sha256);
CREATE INDEX IF NOT EXISTS idx_asset_status ON t_table_asset (status);

CREATE TABLE IF NOT EXISTS t_sheet (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  asset_id BIGINT NOT NULL,
  sheet_index INT,
  sheet_name VARCHAR(255),
  header_row_no INT,
  row_count INT DEFAULT 0,
  col_count INT DEFAULT 0,
  confidence DOUBLE,
  created_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sheet_asset ON t_sheet (asset_id);

CREATE TABLE IF NOT EXISTS t_column (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  sheet_id BIGINT NOT NULL,
  col_index INT,
  col_name VARCHAR(255)
);
CREATE INDEX IF NOT EXISTS idx_column_sheet ON t_column (sheet_id);

CREATE TABLE IF NOT EXISTS t_table_row (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  sheet_id BIGINT NOT NULL,
  row_no INT,
  row_text VARCHAR(4000),
  row_text_lc VARCHAR(4000),
  cells_json CLOB,
  is_header TINYINT DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_row_sheet ON t_table_row (sheet_id);

CREATE TABLE IF NOT EXISTS t_search_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  keyword VARCHAR(255),
  filters VARCHAR(500),
  result_count INT,
  latency_ms INT,
  ip VARCHAR(64),
  created_at TIMESTAMP
);

-- 人员信息库：注册时用"姓名 + 学号"做比对，学科决定这个使用者能查哪些表
CREATE TABLE IF NOT EXISTS t_roster (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(64) NOT NULL,
  student_no VARCHAR(32) NOT NULL,
  org VARCHAR(128),
  subjects VARCHAR(255),
  subject_ids VARCHAR(1000),
  remark VARCHAR(255),
  password_hash VARCHAR(255),
  activation_hash VARCHAR(255),
  activation_expires_at TIMESTAMP,
  activated_at TIMESTAMP,
  created_at TIMESTAMP,
  updated_at TIMESTAMP
);
-- 老库（本轮之前建过 t_roster）补一列「所属机构」；已存在时这条会被 H2 忽略
ALTER TABLE t_roster ADD COLUMN IF NOT EXISTS org VARCHAR(128);
-- 学科改为按 ID 关联：subject_ids 存科目库主键（逗号分隔），subjects 只做展示与筛选
ALTER TABLE t_roster ADD COLUMN IF NOT EXISTS subject_ids VARCHAR(1000);
CREATE INDEX IF NOT EXISTS idx_roster_name ON t_roster (name);
-- 老库把 phone 改成 student_no、以及 student_no 索引的补建，由 RosterSchemaMigration 启动时完成
-- （这里不写 CREATE INDEX ... (student_no)，否则老库上列还没改名，脚本会报错）

-- 账号：使用者的 username 就是学号；role = ADMIN / USER
CREATE TABLE IF NOT EXISTS t_app_user (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(64) NOT NULL,
  name VARCHAR(64),
  password_hash VARCHAR(255) NOT NULL,
  role VARCHAR(16) NOT NULL,
  subjects VARCHAR(255),
  subject_ids VARCHAR(1000),
  enabled TINYINT DEFAULT 1,
  created_at TIMESTAMP,
  last_login_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_user_username ON t_app_user (username);
CREATE INDEX IF NOT EXISTS idx_user_role ON t_app_user (role);
-- 账号侧同步保存学科 ID 快照，登录态不再用学科名做匹配
ALTER TABLE t_app_user ADD COLUMN IF NOT EXISTS subject_ids VARCHAR(1000);
-- 令牌版本：改密码后 +1，旧令牌立即失效
ALTER TABLE t_app_user ADD COLUMN IF NOT EXISTS token_version INT DEFAULT 0;

-- 科目库：管理者单独上传的科目清单，使用者注册时从这里选
CREATE TABLE IF NOT EXISTS t_subject (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(128) NOT NULL,
  remark VARCHAR(255),
  enabled TINYINT DEFAULT 1,
  created_at TIMESTAMP,
  updated_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_subject_name ON t_subject (name);

-- 工作表级授权：哪张工作表属于哪些学科（多对多，全部用主键关联，不再按文件名模糊匹配）
CREATE TABLE IF NOT EXISTS t_sheet_subject (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  sheet_id BIGINT NOT NULL,
  subject_id BIGINT NOT NULL,
  created_at TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sheet_subject ON t_sheet_subject (sheet_id, subject_id);
CREATE INDEX IF NOT EXISTS idx_sheet_subject_subject ON t_sheet_subject (subject_id);
CREATE INDEX IF NOT EXISTS idx_sheet_subject_sheet ON t_sheet_subject (sheet_id);

-- 全局配置：目前存登录公告（cfg_key = announcement），清空内容即等于关闭公告
CREATE TABLE IF NOT EXISTS t_setting (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  cfg_key VARCHAR(64) NOT NULL,
  cfg_value CLOB,
  updated_by VARCHAR(64),
  updated_at TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_setting_key ON t_setting (cfg_key);
-- 账号/学号唯一：并发建档时由数据库兜底（应用层也会先查后插）
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_user_username ON t_app_user (username);
CREATE UNIQUE INDEX IF NOT EXISTS uk_roster_student_no ON t_roster (student_no);
