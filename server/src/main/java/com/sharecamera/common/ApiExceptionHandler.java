package com.sharecamera.common;

import com.sharecamera.report.OperatorAlerts;
import java.net.SocketTimeoutException;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkException;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final OperatorAlerts alerts;

    public ApiExceptionHandler(OperatorAlerts alerts) {
        this.alerts = alerts;
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApi(ApiException e) {
        return respond(e.code(), e.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorResponse> handleBadInput(Exception e) {
        return respond(ErrorCode.VALIDATION, "요청 형식이 올바르지 않아요.");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleOther(Exception e) {
        // Spring MVC's own exceptions (unknown path, wrong method, ...) carry their status.
        if (e instanceof org.springframework.web.ErrorResponse springError) {
            HttpStatusCode status = springError.getStatusCode();
            if (status.value() == 404) {
                return respond(ErrorCode.NOT_FOUND, "찾을 수 없어요.");
            }
            if (status.is4xxClientError()) {
                return ResponseEntity.status(status)
                        .body(new ErrorResponse(ErrorCode.VALIDATION.name(), "요청 형식이 올바르지 않아요."));
            }
        }
        String timedOut = timeout(e);
        if (timedOut != null) {
            log.warn("Temporarily unavailable: {}", timedOut);
            return respond(ErrorCode.TEMPORARILY_UNAVAILABLE, "잠시 후 다시 시도해 주세요.");
        }
        // Log the type and stack only; request bodies and headers (tokens) are never logged.
        log.error("Unhandled exception", e);
        alerts.raiseInBackground(
                "server-error", "처리하지 못한 서버 오류가 났어요: " + e.getClass().getSimpleName());
        return respond(ErrorCode.INTERNAL, "잠시 후 다시 시도해 주세요.");
    }

    /** What timed out (a statement, a lock wait, a storage call), or null for anything else. */
    private static String timeout(Throwable e) {
        boolean storage = false;
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            // 57014: cancelled by statement_timeout; 55P03: lock_timeout.
            if (cause instanceof SQLException sql
                    && ("57014".equals(sql.getSQLState()) || "55P03".equals(sql.getSQLState()))) {
                return "database " + sql.getSQLState();
            }
            storage |= cause instanceof SdkException;
            if (cause instanceof ApiCallTimeoutException
                    || cause instanceof ApiCallAttemptTimeoutException
                    || (storage && cause instanceof SocketTimeoutException)) {
                return "storage " + cause.getClass().getSimpleName();
            }
        }
        return null;
    }

    private static ResponseEntity<ErrorResponse> respond(ErrorCode code, String message) {
        return ResponseEntity.status(code.status()).body(new ErrorResponse(code.name(), message));
    }
}
