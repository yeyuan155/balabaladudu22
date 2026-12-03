-- 可选：MySQL 原生全文索引（中文需 ngram 解析器，MySQL 5.7+ 内置）
-- 数据量达到 10 万行以上、LIKE 扫描变慢时再执行，代码侧需切换为 MATCH...AGAINST 查询
USE tablehub;

ALTER TABLE t_table_row
  ADD FULLTEXT INDEX ft_row_text (row_text_lc) WITH PARSER ngram;

-- 验证：
-- SELECT id, sheet_id, row_no FROM t_table_row
--  WHERE MATCH(row_text_lc) AGAINST ('合同编号' IN BOOLEAN MODE) LIMIT 20;
