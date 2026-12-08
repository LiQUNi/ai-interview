package com.aiinterview.aiinterviewsystem.common.exception;

import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.common.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.Nullable;
import org.springframework.util.unit.DataSize;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** multipart 上传限额（应用配置）；Standalone 测试等无该 Bean 的场景为 null */
    @Nullable
    private final MultipartProperties multipartProperties;

    @Autowired(required = false)
    public GlobalExceptionHandler(MultipartProperties multipartProperties) {
        this.multipartProperties = multipartProperties;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<Void> handleValidationException(MethodArgumentNotValidException e) {
        // 取第一个字段校验错误的提示信息（即校验注解上的 message）
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(fieldError -> fieldError.getDefaultMessage())
                .filter(msg -> msg != null && !msg.isBlank())
                .findFirst()
                .orElse("参数校验失败");
        return Result.error(message);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public Result<Void> handleIllegalArgumentException(IllegalArgumentException e) {
        String message = e.getMessage() == null || e.getMessage().isBlank()
                ? "请求参数不合法"
                : e.getMessage();
        return Result.error(message);
    }

    @ExceptionHandler(AiServiceException.class)
    public Result<Void> handleAiServiceException(AiServiceException e) {
        // AI 配置缺失 / 调用失败 / 超时 / 空响应 / 非法结构 / 校验失败，
        // 消息已在抛出时整理为用户可理解的内容
        String message = e.getMessage() == null || e.getMessage().isBlank()
                ? "AI服务异常，请稍后重试"
                : e.getMessage();
        return Result.error(message);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Result<Void> handleMissingParameterException(MissingServletRequestParameterException e) {
        return Result.error("缺少必要参数：" + e.getParameterName());
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public Result<Void> handleMissingRequestPartException(MissingServletRequestPartException e) {
        // multipart 请求缺少文件字段：给出明确提示，不泄露请求内部细节
        return Result.error(400, "缺少上传文件，请通过 file 字段上传简历文件");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Result<Void> handleMaxUploadSizeExceededException(MaxUploadSizeExceededException e) {
        // multipart 容器在请求解析阶段抛出（覆盖单文件与整个请求两种限制）；
        // Spring Framework 7 的该异常不携带具体限额（构造时传入 -1，实测），
        // 限额从应用配置读取，两种限制同时给出，避免误导
        String fileLimit = multipartProperties == null
                ? "配置上限" : formatDataSize(multipartProperties.getMaxFileSize());
        String requestLimit = multipartProperties == null
                ? "配置上限" : formatDataSize(multipartProperties.getMaxRequestSize());
        return Result.error(400,
                "文件大小超过上传限制（单文件最大 " + fileLimit + " / 整个请求最大 " + requestLimit + "），请精简后重试");
    }

    private static String formatDataSize(DataSize size) {
        long megabytes = size.toMegabytes();
        if (megabytes >= 1) {
            return megabytes + "MB";
        }
        return size.toKilobytes() + "KB";
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleMessageNotReadableException(HttpMessageNotReadableException e) {
        return Result.error("请求体格式不正确");
    }

    @ExceptionHandler(IllegalStateException.class)
    public Result<Void> handleIllegalStateException(IllegalStateException e) {
        // 内部数据异常（状态解析 / 序列化失败等）：原始消息可能含内部状态值，
        // 完整堆栈只记日志供排查，客户端只返回固定提示
        log.error("内部数据状态异常", e);
        return Result.error(500, "系统数据异常，请稍后重试");
    }

    @ExceptionHandler(Exception.class)
    public Result<Void> handleUnexpectedException(Exception e) {
        // 兜底：未预期异常一律记录完整堆栈，不回传任何内部信息（堆栈 / SQL / 密钥等）
        log.error("未预期异常", e);
        return Result.error(500, "系统繁忙，请稍后重试");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatchException(MethodArgumentTypeMismatchException e) {
        return Result.error(400, "参数格式不正确");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public Result<Void> handleNoResourceFoundException(NoResourceFoundException e) {
        return Result.error(404, "接口不存在");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public Result<Void> handleMethodNotSupportedException(HttpRequestMethodNotSupportedException e) {
        return Result.error(405, "请求方式不支持");
    }

}
