package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.config.AppProperties;
import com.tablehub.domain.TableAsset;
import com.tablehub.dto.UploadBatchResult;
import com.tablehub.dto.UploadResult;
import com.tablehub.parse.ParseResult;
import com.tablehub.parse.ParseRouter;
import com.tablehub.repo.AssetRepository;
import com.tablehub.repo.SheetRepository;
import com.tablehub.storage.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** 上传 -> 落盘 -> 解析 -> 入库 的主流程。 */
@Service
public class ImportService {

    private static final Logger log = LoggerFactory.getLogger(ImportService.class);

    private static final Set<String> ALLOWED_EXT = Set.of(
            "xlsx", "xls", "xlsm", "csv", "tsv", "docx", "pdf",
            "png", "jpg", "jpeg", "bmp", "tif", "tiff", "webp"
    );

    private final AssetRepository assetRepository;
    private final SheetRepository sheetRepository;
    private final StorageService storageService;
    private final ParseRouter parseRouter;
    private final SheetWriter sheetWriter;
    private final SheetSubjectService sheetSubjectService;
    private final AppProperties props;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    public ImportService(AssetRepository assetRepository,
                         SheetRepository sheetRepository,
                         StorageService storageService,
                         ParseRouter parseRouter,
                         SheetWriter sheetWriter,
                         SheetSubjectService sheetSubjectService,
                         AppProperties props,
                         org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
        this.assetRepository = assetRepository;
        this.sheetRepository = sheetRepository;
        this.storageService = storageService;
        this.parseRouter = parseRouter;
        this.sheetWriter = sheetWriter;
        this.sheetSubjectService = sheetSubjectService;
        this.props = props;
        this.jdbcTemplate = jdbcTemplate;
    }

    public UploadResult importFile(MultipartFile file, String tags, String uploader) {
        if (file == null || file.isEmpty()) {
            throw new BizException(400, "请选择要上传的文件");
        }
        String originalName = file.getOriginalFilename();
        if (originalName == null || originalName.isBlank()) {
            originalName = "unnamed";
        }
        byte[] data;
        try {
            data = file.getBytes();
        } catch (Exception e) {
            throw new BizException(400, "读取上传文件失败：" + e.getMessage());
        }
        return importBytes(originalName, data, tags, uploader);
    }

    /**
     * 按字节导入：异步上传时请求线程只负责把字节读出来，解析交给后台线程，
     * 这样大文件不会把 HTTP 连接挂死，也不会因为请求结束拿不到 MultipartFile。
     */
    public UploadResult importBytes(String originalName, byte[] data, String tags, String uploader) {
        if (data == null || data.length == 0) {
            throw new BizException(400, "请选择要上传的文件");
        }
        if (originalName == null || originalName.isBlank()) {
            originalName = "unnamed";
        }
        originalName = originalName.replace('\\', '/');
        originalName = originalName.substring(originalName.lastIndexOf('/') + 1);
        String ext = extension(originalName);
        if (!ALLOWED_EXT.contains(ext)) {
            throw new BizException(415, "不支持的文件类型 ." + ext + "，请上传 Excel / CSV / Word / PDF / 图片");
        }
        String sha256 = storageService.sha256(data);

        Optional<TableAsset> existing = assetRepository.findFirstBySha256AndStatusOrderByIdAsc(sha256, "READY");
        if (existing.isPresent()) {
            TableAsset asset = existing.get();
            return new UploadResult(asset.getId(), asset.getName(), asset.getStatus(),
                    asset.getSheetCount(), asset.getRowCount(), true,
                    "该文件已入库，直接复用已有解析结果（如需重新解析请点“重新解析”）");
        }

        StorageService.StoredFile stored;
        try {
            stored = storageService.save(data, ext, sha256);
        } catch (Exception e) {
            throw new BizException(500, "文件保存失败：" + e.getMessage());
        }

        TableAsset asset = new TableAsset();
        asset.setName(originalName);
        asset.setExt(ext);
        asset.setFileSize((long) data.length);
        asset.setSha256(sha256);
        asset.setStoragePath(stored.relativePath());
        asset.setStatus("PARSING");
        asset.setTags(cleanTags(tags));
        asset.setCreatedBy(uploader == null || uploader.isBlank() ? "admin" : uploader);
        assetRepository.save(asset);

        try {
            ParseResult result = parseRouter.parse(ext, stored.absolutePath().toFile());
            if (result.sheets() == null || result.sheets().isEmpty()) {
                throw new BizException(422, "没有从文件里解析出任何表格内容");
            }
            SheetWriter.Summary summary = sheetWriter.write(asset.getId(), result.sheets());
            asset.setSheetCount(summary.sheetCount());
            asset.setRowCount(summary.rowCount());
            asset.setStatus("READY");
            asset.setErrorMsg(null);
            assetRepository.save(asset);
            // 工作表级授权：按工作表名/文件名给每张表打上科目库 ID
            sheetSubjectService.autoAssignAsset(asset.getId());
            log.info("import ok: {} -> {} sheets / {} rows", originalName, summary.sheetCount(), summary.rowCount());
            return new UploadResult(asset.getId(), asset.getName(), "READY",
                    summary.sheetCount(), summary.rowCount(), false, "解析完成");
        } catch (Exception e) {
            // 失败就把这次写进去的东西全撤掉：行/列/工作表/学科关联/资产记录/落盘文件，
            // 不让半成品留在库里（以前失败会留下 PARSING/FAILED 的空壳和孤儿文件）。
            boolean needOcr = e instanceof BizException be && be.getCode() == 4001;
            String message = shorten(e.getMessage());
            rollback(asset);
            log.warn("import failed: {} ({})", originalName, message);
            if (needOcr) {
                throw new BizException(4001, "这份文件是扫描件，需要先做 OCR 才能入库：" + message);
            }
            if (e instanceof BizException be) {
                throw be;
            }
            throw new BizException(500, "解析失败：" + message);
        }
    }

    /** 回滚一次未完成的导入，保证"要么整份入库，要么什么都不留" */
    private void rollback(TableAsset asset) {
        try {
            List<Long> sheetIds = sheetRepository.findByAssetIdOrderBySheetIndexAsc(asset.getId()).stream()
                    .map(s -> s.getId()).toList();
            sheetWriter.clearChildren(sheetIds);
        } catch (Exception ex) {
            log.warn("回滚工作表失败：{}", ex.getMessage());
        }
        try {
            // 先数引用再删记录：同事务里 JPA 的 delete 要 flush 后才从库里消失，先删后查会数到自己
            Long sharing = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM t_table_asset WHERE storage_path = ?", Long.class, asset.getStoragePath());
            assetRepository.deleteById(asset.getId());
            assetRepository.flush();
            if (sharing == null || sharing <= 1) {
                storageService.delete(asset.getStoragePath());
            }
        } catch (Exception ex) {
            log.warn("回滚落盘文件失败：{}", ex.getMessage());
        }
    }

    /**
     * 一次上传多个文件：逐个落盘解析，单份失败只记在这份文件上，不打断整批。
     * 顺序处理，避免同时解析多份大表把内存顶满。
     */
    public UploadBatchResult importFiles(List<MultipartFile> files, String tags, String uploader) {
        List<MultipartFile> valid = files == null ? List.of()
                : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        if (valid.isEmpty()) {
            throw new BizException(400, "请选择要上传的文件");
        }
        int success = 0;
        int duplicated = 0;
        int failed = 0;
        List<UploadBatchResult.Item> items = new ArrayList<>();
        for (MultipartFile file : valid) {
            String name = safeName(file);
            try {
                UploadResult result = importFile(file, tags, uploader);
                if (result.duplicate()) {
                    duplicated++;
                } else {
                    success++;
                }
                items.add(new UploadBatchResult.Item(name, true, result.duplicate(), result.assetId(),
                        result.sheetCount(), result.rowCount(), result.message()));
            } catch (Exception e) {
                failed++;
                String message = e instanceof BizException be ? be.getMessage() : "解析失败：" + e.getMessage();
                log.warn("batch import failed: {} ({})", name, message);
                items.add(new UploadBatchResult.Item(name, false, false, null, 0, 0, message));
            }
        }
        return new UploadBatchResult(valid.size(), success, duplicated, failed, items);
    }

    private String safeName(MultipartFile file) {
        String originalName = file.getOriginalFilename();
        if (originalName == null || originalName.isBlank()) {
            return "unnamed";
        }
        String cleaned = originalName.replace('\\', '/');
        return cleaned.substring(cleaned.lastIndexOf('/') + 1);
    }

    public UploadResult reparse(Long assetId) {
        TableAsset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new BizException(404, "表格不存在"));
        List<Long> sheetIds = sheetRepository.findByAssetIdOrderBySheetIndexAsc(assetId).stream()
                .map(s -> s.getId()).toList();
        sheetWriter.clearChildren(sheetIds);
        asset.setStatus("PARSING");
        asset.setErrorMsg(null);
        assetRepository.save(asset);

        Path file = storageService.resolve(asset.getStoragePath());
        if (!file.toFile().exists()) {
            asset.setStatus("FAILED");
            asset.setErrorMsg("原始文件已丢失，无法重新解析");
            assetRepository.save(asset);
            throw new BizException(410, "原始文件已丢失，无法重新解析");
        }
        try {
            ParseResult result = parseRouter.parse(asset.getExt(), file.toFile());
            SheetWriter.Summary summary = sheetWriter.write(asset.getId(), result.sheets());
            asset.setSheetCount(summary.sheetCount());
            asset.setRowCount(summary.rowCount());
            asset.setStatus("READY");
            assetRepository.save(asset);
            // 重新解析后重打学科标（工作表 ID 未变，直接覆盖关联）
            sheetSubjectService.autoAssignAsset(asset.getId());
            return new UploadResult(asset.getId(), asset.getName(), "READY",
                    summary.sheetCount(), summary.rowCount(), false, "重新解析完成");
        } catch (Exception e) {
            asset.setStatus((e instanceof BizException be && be.getCode() == 4001) ? "NEED_OCR" : "FAILED");
            asset.setErrorMsg(shorten(e.getMessage()));
            assetRepository.save(asset);
            if (e instanceof BizException be) {
                throw be;
            }
            throw new BizException(500, "解析失败：" + e.getMessage());
        }
    }

    private String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            throw new BizException(400, "文件缺少扩展名，无法判断格式");
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String cleanTags(String tags) {
        if (tags == null) {
            return null;
        }
        String cleaned = tags.replace('，', ',').replace('、', ',').replace(';', ',').trim();
        if (cleaned.length() > 250) {
            cleaned = cleaned.substring(0, 250);
        }
        return cleaned.isEmpty() ? null : cleaned;
    }

    private String shorten(String message) {
        if (message == null) {
            return "解析失败";
        }
        return message.length() > 900 ? message.substring(0, 900) : message;
    }
}
