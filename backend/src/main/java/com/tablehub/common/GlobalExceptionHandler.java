package com.tablehub.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.UUID;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ApiResponse<Void> handleBiz(BizException e) {
        return ApiResponse.fail(e.getCode(), e.getMessage());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ApiResponse<Void> handleTooLarge(MaxUploadSizeExceededException e) {
        log.warn("upload too large: {}", e.getMessage());
        return ApiResponse.fail(413, "文件太大：单份不能超过 50MB，一次上传总量不能超过 600MB");
    }

    @ExceptionHandler(MultipartException.class)
    public ApiResponse<Void> handleMultipart(MultipartException e) {
        log.warn("multipart error: {}", e.getMessage());
        return ApiResponse.fail(413, "文件上传失败，可能超过大小限制（默认 50MB）");
    }

    /** 路径参数类型不对（如 /api/tables/abc）：按 400 处理，不回内部异常原文 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        log.warn("bad parameter: {}={}", e.getName(), e.getValue());
        return ApiResponse.fail(400, "参数格式不对：" + e.getName());
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentNotValidException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleBadRequest(Exception e) {
        log.warn("bad request: {}", e.getMessage());
        return ApiResponse.fail(400, "请求参数不完整或格式不对");
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiResponse<Void> handleNotFound(Exception e) {
        return ApiResponse.fail(404, "接口不存在");
    }

    /** 兜底：对外只给一句通用文案 + 错误编号，细节写日志，避免把类名/SQL 片段泄露给前端 */
    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ApiResponse<Void> handleOther(Exception e) {
        String traceId = UUID.randomUUID().toString().substring(0, 8);
        log.error("unexpected error [{}]", traceId, e);
        return ApiResponse.fail(500, "服务内部错误，请稍后重试；如持续出现请联系管理员（错误编号 " + traceId + "）");
    }
}
