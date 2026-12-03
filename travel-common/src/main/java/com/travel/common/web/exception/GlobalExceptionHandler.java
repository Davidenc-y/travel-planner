package com.travel.common.web.exception;

import com.agentic.framework.core.exception.AgenticCodedException;
import com.agentic.framework.lock.core.LockFailureException;
import com.agentic.framework.stream.cancellation.AgenticTurnInterruptSignal;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ControlFlowException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.exception.ExternalApiException;
import com.travel.common.result.R;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.validation.ConstraintViolationException;
import java.util.Locale;

/**
 * 全局异常处理器（M6-9 P2：自 travel-common 迁移至 travel-web-mvc（该模块已于 2026-09-14 D-1a 删除），行为不变）。
 *
 * <p>统一捕获所有异常，返回标准 R&lt;Void&gt; 响应。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** M3-6：业务异常 HTTP 状态对齐开关（默认 false 保持 HTTP 200 + body code 兼容旧契约） */
    @org.springframework.beans.factory.annotation.Value("${travel.api.http-status-aligned:false}")
    private boolean httpStatusAligned;

    /**
     * 锁获取失败（BP-6/E-92 终清：框架自持 LockFailureException——原业务 common
     * LockAcquireException 随迁移终删；BL-4：40901 用户文案外提承载点，
     * 响应与迁移前逐字节一致）。
     */
    @ExceptionHandler(LockFailureException.class)
    public R<Void> handleLockFailure(LockFailureException e, HttpServletResponse response) {
        log.warn("锁获取失败: code={}", e.getCode());
        if (httpStatusAligned) {
            response.setStatus(409);
        }
        return R.fail(e.getCode(), "操作频繁，请稍后重试");
    }

    @ExceptionHandler(BusinessException.class)
    public R<Void> handleBusiness(BusinessException e, HttpServletResponse response) {
        log.warn("业务异常: code={}, msg={}", e.getCode(), e.getMessage());
        if (httpStatusAligned) {
            response.setStatus(ErrorCode.of(e.getCode()).httpStatus());
        }
        return R.fail(e.getCode(), e.getMessage());
    }

    /**
     * 参数校验失败（@RequestBody @Valid）
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public R<Void> handleValidation(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(this::formatFieldError)
                .reduce((a, b) -> a + "; " + b)
                .orElse("参数校验失败");
        log.warn("参数校验失败: {}", msg);
        return R.fail(40001, msg);
    }

    /**
     * 参数校验失败（@RequestParam @PathVariable）
     */
    @ExceptionHandler(ConstraintViolationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public R<Void> handleConstraintViolation(ConstraintViolationException e) {
        String msg = e.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                .reduce((a, b) -> a + "; " + b)
                .orElse("参数校验失败");
        log.warn("参数校验失败: {}", msg);
        return R.fail(40001, msg);
    }

    /**
     * 参数类型不匹配
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public R<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        String msg = "参数类型错误: " + e.getName() + " 期望 " + e.getRequiredType();
        log.warn("参数类型错误: {}", msg);
        return R.fail(40002, msg);
    }

    /**
     * 非法参数
     */
    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public R<Void> handleIllegalArgument(IllegalArgumentException e) {
        // CE-D4②：内部细节入日志不外抛（通用文案对外）
        log.warn("非法参数: {}", e.getMessage());
        return R.fail(40002, "请求参数不合法");
    }

    /**
     * 外部 API 异常
     */
    @ExceptionHandler(ExternalApiException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public R<Void> handleExternalApi(ExternalApiException e) {
        // CE-D4②：内部细节入日志不外抛（状态码保留既有 e.getCode() 契约）
        log.error("外部 API 异常: api={}, msg={}", e.getApiName(), e.getMessage(), e);
        return R.fail(e.getCode(), "外部服务暂不可用");
    }

    /**
     * M4 联调轮：未映射端点统一 404（此前被兜底成 500）
     */
    @ExceptionHandler(NoResourceFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public R<Void> handleNoResource(NoResourceFoundException e) {
        log.warn("资源不存在: {}", e.getResourcePath());
        return R.fail(40401, "资源不存在");
    }

    /** CW-F9a（#111）：请求方法不支持 → 405 + METHOD_NOT_ALLOWED(40501) */
    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    @ResponseStatus(HttpStatus.METHOD_NOT_ALLOWED)
    public R<Void> handleMethodNotSupported(org.springframework.web.HttpRequestMethodNotSupportedException e) {
        log.warn("请求方法不支持: method={}", e.getMethod());
        return R.fail(com.travel.common.exception.ErrorCode.METHOD_NOT_ALLOWED.getCode(), "请求方法不支持");
    }

    /** CW-F9a（#111）：媒体类型不支持 → 415 + MEDIA_TYPE_UNSUPPORTED(41501) */
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    @ResponseStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
    public R<Void> handleMediaTypeNotSupported(org.springframework.web.HttpMediaTypeNotSupportedException e) {
        log.warn("请求内容类型不支持: contentType={}", e.getContentType());
        return R.fail(com.travel.common.exception.ErrorCode.MEDIA_TYPE_UNSUPPORTED.getCode(), "请求内容类型不支持");
    }

    /** CW-F9a（#111）：标准请求参数/请求体/方法校验异常 → 400 + BAD_REQUEST(40001)，固定文案不回显异常原文 */
    @ExceptionHandler({
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            org.springframework.web.bind.ServletRequestBindingException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.HandlerMethodValidationException.class
    })
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public R<Void> handleBadServletRequest(Exception e) {
        log.warn("请求参数或请求体非法: type={}", e.getClass().getSimpleName());
        return R.fail(com.travel.common.exception.ErrorCode.BAD_REQUEST.getCode(), "请求参数错误");
    }

    /** CW-F9a（#111）：异步请求超时 → 503 + EXTERNAL_API/SERVICE_UNAVAILABLE(50301) */
    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestTimeoutException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public R<Void> handleAsyncTimeout(org.springframework.web.context.request.async.AsyncRequestTimeoutException e) {
        log.warn("异步请求超时");
        return R.fail(com.travel.common.exception.ErrorCode.EXTERNAL_API.getCode(), "服务暂不可用，请稍后重试");
    }

    /** CW-F9a（#111）：ErrorResponseException / ResponseStatusException 沿用其状态码 + BAD_REQUEST(40001) */
    @ExceptionHandler({
            org.springframework.web.ErrorResponseException.class,
            org.springframework.web.server.ResponseStatusException.class
    })
    public org.springframework.http.ResponseEntity<R<Void>> handleErrorResponse(
            org.springframework.web.ErrorResponse e) {
        int status = e.getStatusCode().value();
        log.warn("HTTP 状态异常: status={}", status);
        return org.springframework.http.ResponseEntity.status(status)
                .body(R.fail(com.travel.common.exception.ErrorCode.BAD_REQUEST.getCode(), "请求处理失败"));
    }

    /**
     * 兜底异常
     */
    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public R<Void> handleGeneric(Exception e, HttpServletResponse response) {
        // M7-8：SSE 客户端断开（浏览器关闭/切页）会触发容器异步错误分发，
        // 此时响应已提交且 Content-Type 为 text/event-stream，无法写回 R 对象；
        // 直接降级为 DEBUG 并返回 null（@ResponseStatus 使 Spring 跳过响应体写入），
        // 避免“系统异常 ERROR + No converter WARN + Servlet.service ERROR”日志噪音。
        if (isSseResponse(response)) {
            log.debug("[GlobalExceptionHandler] SSE 流客户端已断开，忽略异常: {}", e.getMessage());
            return null;
        }
        // AA-1a：控制流中断标记收编（M7-8 同根异径——prepareStream 阶段 SSE 头未
        // flush、Content-Type 仍 JSON，预期轮次中断此前落入 ERROR+50000）。
        // 序位于 SSE 检查之后：SSE 已建立路径保持 M7-8 DEBUG 降噪不回归。
        // BR-1（R2）：TurnInterruptedException 改挂框架 AgenticTurnInterruptSignal
        // （ControlFlowException implements 删）——根因分支增补框架族，log/响应与
        // 原标记分支逐字节等价（log.info+40906+「轮次已中断」）；业务侧标记分支保留。
        Throwable rootCause = findRootCause(e);
        if (rootCause instanceof AgenticTurnInterruptSignal signal) {
            log.info("控制流中断: {}", e.getMessage());
            return R.fail(signal.getCode(), "轮次已中断");
        }
        if (rootCause instanceof ControlFlowException) {
            log.info("控制流中断: {}", e.getMessage());
            return R.fail(40906, "轮次已中断");
        }
        // BR-1（R1 接口形态·语法实锚修正）：编码异常 passthrough 协议位——纯接口不可作
        // @ExceptionHandler 参数（仅收 Throwable 子型，编译实锚），映射分支落位本处根因
        // instanceof（与 40906 分支同型）。现有可达路由零变：BusinessException 由专属
        // handleBusiness 承接（更具体不落此处）；本分支承接未来框架编码实现的 HTTP
        // 透传位（当前无生产者）。
        if (rootCause instanceof AgenticCodedException coded) {
            log.warn("业务异常: code={}, msg={}", coded.getCode(), rootCause.getMessage());
            return R.fail(coded.getCode(), rootCause.getMessage());
        }
        log.error("系统异常", e);
        return R.fail(50000, "系统异常，请稍后重试");
    }

    private Throwable findRootCause(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root;
    }

    private boolean isSseResponse(HttpServletResponse response) {
        String contentType = response.getContentType();
        return contentType != null
                && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream");
    }

    private String formatFieldError(FieldError f) {
        return f.getField() + ": " + f.getDefaultMessage();
    }
}
