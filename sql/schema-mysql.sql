-- ============================================================
-- 表格库检索系统 · MySQL 8.0 建库脚本
-- 用法：mysql -u root -p < schema-mysql.sql
-- ============================================================
CREATE DATABASE IF NOT EXISTS tablehub
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_general_ci;

USE tablehub;

-- 1. 表格资产：一次上传 = 一份资产（一个文件）
CREATE TABLE IF NOT EXISTS t_table_asset (
  id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  name          VARCHAR(255) NOT NULL                COMMENT '原始文件名',
  ext           VARCHAR(16)           DEFAULT NULL   COMMENT '扩展名 xlsx/xls/csv/docx/pdf',
  file_size     BIGINT                DEFAULT 0      COMMENT '字节数',
  sha256        VARCHAR(64)           DEFAULT NULL   COMMENT '文件指纹，用于秒传与去重',
  storage_path  VARCHAR(512)          DEFAULT NULL   COMMENT '对象存储/本地相对路径',
  status        VARCHAR(16)           DEFAULT 'PARSING' COMMENT 'PARSING/READY/FAILED/NEED_OCR',
  sheet_count   INT                   DEFAULT 0      COMMENT '工作表数量',
  row_count     INT                   DEFAULT 0      COMMENT '入库行总数',
  tags          VARCHAR(255)          DEFAULT NULL   COMMENT '标签，英文逗号分隔',
  error_msg     VARCHAR(1000)         DEFAULT NULL   COMMENT '解析失败原因',
  created_by    VARCHAR(64)           DEFAULT NULL   COMMENT '上传人',
  created_at    DATETIME              DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_asset_sha256 (sha256),
  KEY idx_asset_status (status),
  KEY idx_asset_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '表格资产（文件级）';

-- 2. 工作表：一个 xlsx 的多 sheet、docx 的多个表格、pdf 的每一页都落在这里
CREATE TABLE IF NOT EXISTS t_sheet (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  asset_id      BIGINT       NOT NULL,
  sheet_index   INT          DEFAULT 0      COMMENT '文件内顺序，0 起',
  sheet_name    VARCHAR(255) DEFAULT NULL   COMMENT 'Sheet 名 / 表格N / 第N页',
  header_row_no INT          DEFAULT NULL   COMMENT '表头所在行号（1 起，NULL 表示未识别到表头）',
  row_count     INT          DEFAULT 0      COMMENT '该表行数（含表头）',
  col_count     INT          DEFAULT 0      COMMENT '列数',
  confidence    DOUBLE       DEFAULT 1      COMMENT '解析置信度 0~1，PDF/OCR 会偏低',
  created_at    DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_sheet_asset (asset_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '工作表';

-- 3. 列元数据：表头文本，用于"命中列名"展示与筛选
CREATE TABLE IF NOT EXISTS t_column (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  sheet_id   BIGINT       NOT NULL,
  col_index  INT          DEFAULT 0      COMMENT '列序号，0 起',
  col_name   VARCHAR(255) DEFAULT NULL   COMMENT '表头文本，未识别时为 列N',
  PRIMARY KEY (id),
  KEY idx_column_sheet (sheet_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '列元数据';

-- 4. 行索引：检索的主战场（row_text 为整行文本，cells_json 为原始单元格）
CREATE TABLE IF NOT EXISTS t_table_row (
  id         BIGINT   NOT NULL AUTO_INCREMENT,
  sheet_id   BIGINT   NOT NULL,
  row_no     INT      DEFAULT 0      COMMENT '文件内行号，1 起（Excel 第 1 行即 1）',
  row_text   LONGTEXT DEFAULT NULL   COMMENT '整行拼接文本，用于展示',
  row_text_lc LONGTEXT DEFAULT NULL  COMMENT '整行小写文本，检索字段（避免对 LONGTEXT 做 LOWER）',
  cells_json LONGTEXT DEFAULT NULL   COMMENT '单元格数组 JSON，用于原样还原与高亮',
  is_header  TINYINT(1) DEFAULT 0    COMMENT '1=表头行',
  PRIMARY KEY (id),
  KEY idx_row_sheet (sheet_id),
  KEY idx_row_sheet_rowno (sheet_id, row_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '行级索引';

-- 5. 检索日志：用于热词分析、慢查询优化
CREATE TABLE IF NOT EXISTS t_search_log (
  id           BIGINT       NOT NULL AUTO_INCREMENT,
  keyword      VARCHAR(255) DEFAULT NULL,
  filters      VARCHAR(500) DEFAULT NULL COMMENT 'assetId/sheetId/tag 等过滤条件',
  result_count INT          DEFAULT 0,
  latency_ms   INT          DEFAULT 0,
  ip           VARCHAR(64)  DEFAULT NULL,
  created_at   DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_log_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '检索日志';

-- 6. 用户（MVP 阶段可只保留 admin），正式启用鉴权时使用
CREATE TABLE IF NOT EXISTS t_user (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  username      VARCHAR(64)  NOT NULL,
  password_hash VARCHAR(128) NOT NULL COMMENT 'BCrypt',
  role          VARCHAR(16)  DEFAULT 'USER' COMMENT 'ADMIN/USER',
  enabled       TINYINT(1)   DEFAULT 1,
  created_at    DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户';

-- 7. 人员信息库：注册时用"姓名 + 学号"比对，学科决定这个使用者能查哪些表
CREATE TABLE IF NOT EXISTS t_roster (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  name       VARCHAR(64)  NOT NULL,
  student_no VARCHAR(32)  NOT NULL COMMENT '学号，注册时作为登录账号',
  org        VARCHAR(128) COMMENT '所属机构，仅档案信息，与注册无关',
  subjects   VARCHAR(255) COMMENT '历史列：本轮起学科改由科目库维护',
  remark     VARCHAR(255),
  password_hash         VARCHAR(255) NULL COMMENT '学生本人密码哈希（password 模式）',
  activation_hash       VARCHAR(255) NULL COMMENT '一次性激活码哈希',
  activation_expires_at DATETIME     NULL COMMENT '激活码过期时间',
  activated_at          DATETIME     NULL COMMENT '首次激活时间',
  created_at DATETIME     DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_roster_student_no (student_no),
  KEY idx_roster_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '人员信息库';

-- 8. 登录账号：使用者 username = 学号，role = ADMIN / USER
CREATE TABLE IF NOT EXISTS t_app_user (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  username      VARCHAR(64)  NOT NULL COMMENT '使用者为学号；管理者为系统账号',
  name          VARCHAR(64),
  password_hash VARCHAR(255) NOT NULL COMMENT 'PBKDF2 盐哈希',
  role          VARCHAR(16)  NOT NULL COMMENT 'ADMIN/USER',
  subjects      VARCHAR(255) COMMENT '使用者可查的学科，逗号分隔',
  enabled       TINYINT(1)   DEFAULT 1,
  subject_ids   VARCHAR(1000) COMMENT '学科 ID 快照',
  token_version INT          DEFAULT 0 COMMENT '令牌版本，改密码 +1',
  created_at    DATETIME     DEFAULT CURRENT_TIMESTAMP,
  last_login_at DATETIME,
  PRIMARY KEY (id),
  UNIQUE KEY uk_app_user_username (username),
  KEY idx_app_user_role (role)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '登录账号';

-- 9. 科目库：管理者单独上传的科目清单，使用者注册时从这里选
CREATE TABLE IF NOT EXISTS t_subject (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  name       VARCHAR(128) NOT NULL COMMENT '科目名称，与表格文件名/工作表名做包含匹配',
  remark     VARCHAR(255),
  enabled    TINYINT(1)   DEFAULT 1,
  created_at DATETIME     DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_subject_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '科目库';


