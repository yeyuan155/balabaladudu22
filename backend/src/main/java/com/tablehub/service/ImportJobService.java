package com.tablehub.service;

import com.tablehub.dto.UploadBatchResult;
import com.tablehub.dto.UploadResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 异步导入：上传接口立刻返回 jobId，解析在后台单线程排队跑，前端轮询进度。
 * 这样 20 万行的表不会把请求挂到浏览器超时，也不会因为一次点选多个文件把线程池打满。
 *
 * 任务状态只放在内存里（系统本身就是单机单实例），进程重启后未完成任务会被丢弃，
 * 但已入库的数据不受影响；用户重新上传会命中 sha256 去重。
 */
@Service
public class ImportJobService {

    private static final Logger log = LoggerFactory.getLogger(ImportJobService.class);
    private static final int MAX_JOBS = 30;
    private static final int MAX_QUEUE = 3;

    private final ImportService importService;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "import-worker");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private int queued = 0;

    public ImportJobService(ImportService importService) {
        this.importService = importService;
    }

    public static class Job {
        public final String id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        public final int total;
        public final LocalDateTime createdAt = LocalDateTime.now();
        public volatile int done = 0;
        public volatile String phase = "排队中";
        public volatile String status = "RUNNING";
        public volatile String error;
        public volatile LocalDateTime finishedAt;
        public final List<UploadBatchResult.Item> items = new ArrayList<>();
        public volatile int success = 0;
        public volatile int duplicated = 0;
        public volatile int failed = 0;

        Job(int total) {
            this.total = total;
        }

        int percent() {
            if (total <= 0) {
                return 0;
            }
            return Math.min(100, (int) Math.round(done * 100.0 / total));
        }
    }

    public record JobView(String id, String status, int total, int done, int percent, String phase,
                          int success, int duplicated, int failed, String error,
                          List<UploadBatchResult.Item> items) {
    }

    /** 同步把文件字节读出来（请求结束后 MultipartFile 就失效了），再交给后台线程 */
    public JobView submit(List<MultipartFile> files, String tags, String uploader) {
        List<MultipartFile> valid = files == null ? List.of()
                : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        if (valid.isEmpty()) {
            throw new com.tablehub.common.BizException(400, "请选择要上传的文件");
        }
        List<String> names = new ArrayList<>();
        List<byte[]> payload = new ArrayList<>();
        for (MultipartFile file : valid) {
            String name = file.getOriginalFilename();
            if (name == null || name.isBlank()) {
                name = "unnamed";
            }
            names.add(name.replace('\\', '/').replaceAll("^.*/", ""));            try {
                payload.add(file.getBytes());
            } catch (Exception e) {
                throw new com.tablehub.common.BizException(400, "读取上传文件失败：" + e.getMessage());
            }
        }
        Job job = new Job(valid.size());
        synchronized (jobs) {
            if (queued >= MAX_QUEUE) {
                throw new com.tablehub.common.BizException(429, "还有 " + queued + " 批文件在处理，请等这一批完成再上传");
            }
            queued++;
            jobs.put(job.id, job);
            trim();
        }
        executor.submit(() -> run(job, names, payload, tags, uploader));
        return view(job);
    }

    public JobView get(String id) {
        Job job;
        synchronized (jobs) {
            job = jobs.get(id);
        }
        if (job == null) {
            throw new com.tablehub.common.BizException(404, "任务不存在或已过期");
        }
        return view(job);
    }

    private void run(Job job, List<String> names, List<byte[]> payload, String tags, String uploader) {
        job.phase = "开始解析";
        try {
            for (int i = 0; i < names.size(); i++) {
                String name = names.get(i);
                job.phase = "正在处理 " + name + "（" + (i + 1) + "/" + names.size() + "）";
                try {
                    UploadResult result = importService.importBytes(name, payload.get(i), tags, uploader);
                    if (result.duplicate()) {
                        job.duplicated++;
                    } else {
                        job.success++;
                    }
                    synchronized (job.items) {
                        job.items.add(new UploadBatchResult.Item(name, true, result.duplicate(), result.assetId(),
                                result.sheetCount(), result.rowCount(), result.message()));
                    }
                } catch (Exception e) {
                    job.failed++;
                    String message = e instanceof com.tablehub.common.BizException be ? be.getMessage()
                            : "解析失败：" + e.getMessage();
                    log.warn("async import failed: {} ({})", name, message);
                    synchronized (job.items) {
                        job.items.add(new UploadBatchResult.Item(name, false, false, null, 0, 0, message));
                    }
                }
                job.done++;
                // 每份文件处理完就把字节放掉，避免大文件一直占内存
                payload.set(i, null);
            }
            job.status = "DONE";
            job.phase = "全部完成";
        } catch (Exception e) {
            job.status = "FAILED";
            job.error = e.getMessage();
            job.phase = "任务异常中断";
            log.error("import job {} aborted", job.id, e);
        } finally {
            job.finishedAt = LocalDateTime.now();
            synchronized (jobs) {
                queued = Math.max(0, queued - 1);
            }
        }
    }

    private JobView view(Job job) {
        List<UploadBatchResult.Item> snapshot;
        synchronized (job.items) {
            snapshot = List.copyOf(job.items);
        }
        return new JobView(job.id, job.status, job.total, job.done, job.percent(), job.phase,
                job.success, job.duplicated, job.failed, job.error, snapshot);
    }

    /** 只留最近 MAX_JOBS 个任务，且不动还在跑的 */
    private void trim() {
        while (jobs.size() > MAX_JOBS) {
            String oldest = null;
            for (Map.Entry<String, Job> entry : jobs.entrySet()) {
                if ("RUNNING".equals(entry.getValue().status)) {
                    continue;
                }
                oldest = entry.getKey();
                break;
            }
            if (oldest == null) {
                break;
            }
            jobs.remove(oldest);
        }
    }
}
