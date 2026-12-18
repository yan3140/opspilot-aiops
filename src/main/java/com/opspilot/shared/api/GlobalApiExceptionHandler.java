package com.opspilot.shared.api;

import com.opspilot.alert.exception.AlertIngestionPendingException;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.knowledge.exception.InvalidKnowledgeDocumentException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalApiExceptionHandler {

    @ExceptionHandler(AlertRateLimitedException.class)
    public ResponseEntity<ApiResponse<Void>> handleRateLimit(AlertRateLimitedException exception) {
        return failure(ApiErrorCode.ALERT_RATE_LIMITED, null);
    }

    @ExceptionHandler(AlertIngestionPendingException.class)
    public ResponseEntity<ApiResponse<Void>> handlePending(AlertIngestionPendingException exception) {
        return failure(ApiErrorCode.ALERT_INGESTION_PENDING, null);
    }

    @ExceptionHandler(InvalidKnowledgeDocumentException.class)
    public ResponseEntity<ApiResponse<String>> handleInvalidKnowledgeDocument(
        InvalidKnowledgeDocumentException exception
    ) {
        return failure(ApiErrorCode.KNOWLEDGE_DOCUMENT_INVALID, exception.getMessage());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<String>> handleOversizedUpload(MaxUploadSizeExceededException exception) {
        return failure(ApiErrorCode.KNOWLEDGE_DOCUMENT_INVALID, "单个知识文档不能超过 10MB");
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingRequestPart(MissingServletRequestPartException exception) {
        return failure(ApiErrorCode.INVALID_REQUEST, null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Map<String, String>>> handleValidation(
        MethodArgumentNotValidException exception
    ) {
        Map<String, String> errors = exception.getBindingResult().getFieldErrors().stream()
            .collect(Collectors.toMap(
                FieldError::getField,
                FieldError::getDefaultMessage,
                (first, ignored) -> first,
                LinkedHashMap::new
            ));
        return failure(ApiErrorCode.INVALID_REQUEST, errors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(HttpMessageNotReadableException exception) {
        return failure(ApiErrorCode.INVALID_REQUEST, null);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiResponse<String>> handleNotFound(ResourceNotFoundException exception) {
        return failure(ApiErrorCode.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception exception) {
        return failure(ApiErrorCode.INTERNAL_ERROR, null);
    }

    private <T> ResponseEntity<ApiResponse<T>> failure(ApiErrorCode errorCode, T data) {
        return ResponseEntity.status(errorCode.status()).body(ApiResponse.failure(errorCode, data));
    }
}
