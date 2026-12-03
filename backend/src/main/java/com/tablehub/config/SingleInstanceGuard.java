package com.tablehub.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 单实例锁：H2 是嵌入式库，同一份 data 目录只能被一个进程打开。
 *
 * <p>必须在 Spring 启动之前抢锁（main 里第一件事）——等 Spring 起来再抢就晚了：
 * 数据源初始化会先去开 H2 文件，第二个进程只会看到一堆 H2 的文件锁异常，
 * 用户根本看不懂发生了什么。</p>
 *
 * <p>需要跑第二个实例（例如临时做迁移）时加 --app.single-instance-lock=false
 * 或设环境变量 TABLEHUB_SINGLE_INSTANCE=false。</p>
 */
public final class SingleInstanceGuard {

    private static final Logger log = LoggerFactory.getLogger(SingleInstanceGuard.class);

    /** 持住不释放：进程活着就一直占着，进程退出时由操作系统释放 */
    @SuppressWarnings("unused")
    private static FileLock lock;
    @SuppressWarnings("unused")
    private static RandomAccessFile lockFile;

    private SingleInstanceGuard() {
    }

    public static void acquire() {
        if (!enabled()) {
            return;
        }
        try {
            Path storageRoot = Paths.get(storageRoot()).toAbsolutePath().normalize();
            Path dataDir = storageRoot.getParent();
            if (dataDir == null) {
                return;
            }
            Path dir = dataDir.resolve("data");
            Files.createDirectories(dir);
            Path file = dir.resolve(".instance.lock");
            lockFile = new RandomAccessFile(file.toFile(), "rw");
            FileChannel channel = lockFile.getChannel();
            lock = channel.tryLock();
            if (lock == null) {
                log.error("已有另一个 TableHub 进程在使用 {}，本进程退出。", dir);
                System.err.println("TableHub 已经在运行了（" + dir + " 被占用），请不要重复启动。");
                System.exit(2);
            }
            log.info("单实例锁已持有：{}", file);
        } catch (Exception e) {
            // 锁文件不可写不该阻断启动（例如只读目录的演示环境），记一条告警即可
            log.warn("单实例锁初始化失败（不影响启动）：{}", e.getMessage());
        }
    }

    private static boolean enabled() {
        String prop = System.getProperty("app.single-instance-lock");
        if (prop != null) {
            return !"false".equalsIgnoreCase(prop.trim());
        }
        String env = System.getenv("TABLEHUB_SINGLE_INSTANCE");
        if (env != null) {
            return !"false".equalsIgnoreCase(env.trim());
        }
        return true;
    }

    private static String storageRoot() {
        String prop = System.getProperty("app.storage-root");
        if (prop != null && !prop.isBlank()) {
            return prop;
        }
        String env = System.getenv("TABLEHUB_STORAGE_ROOT");
        if (env != null && !env.isBlank()) {
            return env;
        }
        return "./storage";
    }
}
