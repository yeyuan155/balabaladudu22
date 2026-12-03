package com.tablehub.service;

import com.tablehub.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 日常维护：检索日志按天清理、磁盘孤儿文件清理。
 * 两者都可以在管理界面手动触发，也会在每天 03:30 自动跑一遍。
 */
@Service
public class MaintenanceService {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceService.class);

    private final JdbcTemplate jdbc;
    private final AppProperties props;

    public MaintenanceService(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    /** 删掉超过保留天数的检索日志；返回删除条数 */
    @Transactional
    public int purgeSearchLogs(int keepDays) {
        int days = Math.max(7, Math.min(keepDays, 3650));
        Integer removed = jdbc.update(
                "DELETE FROM t_search_log WHERE created_at IS NOT NULL AND created_at < ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusDays(days)));
        if (removed != null && removed > 0) {
            log.info("清理检索日志 {} 条（保留 {} 天）", removed, days);
        }
        return removed == null ? 0 : removed;
    }

    public record CleanupResult(int deletedFiles, long freedBytes, int keptFiles, List<String> samples) {
    }

    /**
     * 扫描 storage 目录，删掉数据库里已经没有资产引用的文件。
     * dryRun=true 只统计不删，供管理员先看一眼。
     */
    public CleanupResult cleanOrphanFiles(boolean dryRun) {
        Path root = Paths.get(props.getStorageRoot()).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            return new CleanupResult(0, 0, 0, List.of());
        }
        Set<String> referenced = new HashSet<>();
        for (String path : jdbc.queryForList("SELECT storage_path FROM t_table_asset WHERE storage_path IS NOT NULL",
                String.class)) {
            if (path != null) {
                referenced.add(root.resolve(path).normalize().toString());
            }
        }
        int deleted = 0;
        long freed = 0;
        int kept = 0;
        List<String> samples = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> files = walk.filter(Files::isRegularFile).toList();
            for (Path file : files) {
                if (referenced.contains(file.normalize().toString())) {
                    kept++;
                    continue;
                }
                long size = 0;
                try {
                    size = Files.size(file);
                } catch (IOException ignored) {
                    // 拿不到大小按 0 计
                }
                if (!dryRun) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException e) {
                        log.warn("删除孤儿文件失败 {}：{}", file, e.getMessage());
                        continue;
                    }
                }
                deleted++;
                freed += size;
                if (samples.size() < 10) {
                    samples.add(root.relativize(file).toString());
                }
            }
        } catch (IOException e) {
            log.warn("扫描 storage 失败：{}", e.getMessage());
        }
        if (!dryRun && deleted > 0) {
            log.info("清理孤儿文件 {} 个，释放 {} KB", deleted, freed / 1024);
        }
        return new CleanupResult(deleted, freed, kept, samples);
    }

    /** 每天 03:30 自动清日志，避免 t_search_log 无限增长 */
    @Scheduled(cron = "0 30 3 * * *")
    public void dailyPurge() {
        try {
            purgeSearchLogs(props.getSearchLogKeepDays());
        } catch (Exception e) {
            log.warn("定时清理检索日志失败：{}", e.getMessage());
        }
    }
}
