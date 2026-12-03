package com.tablehub.storage;

import com.tablehub.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/** 本地磁盘存储；换成 MinIO/OSS 时只需替换本实现。 */
@Service
public class StorageService {

    private static final Logger log = LoggerFactory.getLogger(StorageService.class);
    private static final DateTimeFormatter DATE_DIR = DateTimeFormatter.ofPattern("yyyy/MM");

    private final AppProperties props;

    public StorageService(AppProperties props) {
        this.props = props;
    }

    public record StoredFile(String relativePath, Path absolutePath) {
    }

    public String sha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("计算文件指纹失败", e);
        }
    }

    public StoredFile save(byte[] data, String ext, String sha256) throws IOException {
        String dir = LocalDate.now().format(DATE_DIR) + "/" + sha256.substring(0, 2);
        Path base = root();
        Path dirPath = base.resolve(dir);
        Files.createDirectories(dirPath);
        String fileName = sha256 + "." + ext;
        Path target = dirPath.resolve(fileName);
        if (!Files.exists(target)) {
            Files.write(target, data);
        }
        return new StoredFile(dir + "/" + fileName, target);
    }

    public Path resolve(String relativePath) {
        return root().resolve(relativePath).normalize();
    }

    /** 删除存储目录下的文件；路径逃逸出根目录的一律拒绝。返回是否真的删掉了 */
    public boolean delete(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return false;
        }
        Path base = root();
        Path target = base.resolve(relativePath).normalize();
        if (!target.startsWith(base) || target.equals(base)) {
            log.warn("拒绝删除存储目录之外的文件：{}", relativePath);
            return false;
        }
        try {
            boolean removed = Files.deleteIfExists(target);
            // 顺手清掉空的年月/哈希目录，避免目录越堆越多
            Path parent = target.getParent();
            if (removed && parent != null && parent.startsWith(base) && !parent.equals(base)) {
                try (var entries = Files.list(parent)) {
                    if (entries.findAny().isEmpty()) {
                        Files.deleteIfExists(parent);
                    }
                } catch (Exception ignored) {
                    // 目录非空或被占用：留着即可
                }
            }
            if (!removed) {
                log.warn("要删除的文件已经不在磁盘上：{}", target);
            }
            return removed;
        } catch (Exception e) {
            log.warn("删除文件失败：{}（{}）", target, e.getMessage());
            return false;
        }
    }

    private Path root() {
        return Paths.get(props.getStorageRoot()).toAbsolutePath().normalize();
    }
}
