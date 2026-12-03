package com.tablehub.parse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tablehub.common.BizException;
import com.tablehub.config.AppProperties;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 图片 / 扫描件：把文件转 base64 调外部 OCR 服务（PaddleOCR、云 OCR 均可封装成同一协议）。
 * 协议：POST {endpoint}  body {"filename":"a.png","contentBase64":"..."} 返回 {"rows":[["姓名","金额"],...]}
 * 未配置 endpoint 时抛出 4001，资产状态记为 NEED_OCR。
 */
@Component
public class ImageOcrParser implements TableParser {

    private static final Set<String> IMAGE_EXTS = Set.of("png", "jpg", "jpeg", "bmp", "tif", "tiff", "webp");

    private final AppProperties props;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    public ImageOcrParser(AppProperties props, ObjectMapper objectMapper) {
        this.props = props;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String ext) {
        return IMAGE_EXTS.contains(ext);
    }

    @Override
    public ParseResult parse(File file) throws Exception {
        String endpoint = props.getOcr().getEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            throw new BizException(4001, "图片/扫描件需要 OCR 服务：请配置 app.ocr.endpoint，或先转成 Excel/CSV 上传");
        }

        Map<String, String> payload = Map.of(
                "filename", file.getName(),
                "contentBase64", Base64.getEncoder().encodeToString(Files.readAllBytes(file.toPath()))
        );
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(props.getOcr().getTimeoutSeconds()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new BizException(4003, "OCR 服务返回 HTTP " + response.statusCode());
        }

        JsonNode root = objectMapper.readTree(response.body());
        JsonNode rowsNode = root.path("rows");
        if (rowsNode.isMissingNode() || !rowsNode.isArray()) {
            JsonNode data = root.path("data");
            rowsNode = data.path("rows");
        }
        if (!rowsNode.isArray() || rowsNode.isEmpty()) {
            throw new BizException(4004, "OCR 未识别到表格内容，请提高图片清晰度后重试");
        }

        List<RowLine> rows = new ArrayList<>();
        int rowNo = 0;
        for (JsonNode rowNode : rowsNode) {
            rowNo++;
            List<String> cells = new ArrayList<>();
            for (JsonNode cellNode : rowNode) {
                cells.add(cellNode.asText("").trim());
            }
            rows.add(new RowLine(rowNo, cells));
        }
        return new ParseResult(List.of(SheetAssembler.build("OCR", rows, 0.6)), "ocr");
    }
}
