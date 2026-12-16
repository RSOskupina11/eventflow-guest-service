package com.eventflow.guest.web.error;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(EventNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleEventNotFound(EventNotFoundException ex, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, "Event Not Found", ex.getMessage(), "event-not-found", request);
    }

    @ExceptionHandler(GuestNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleGuestNotFound(GuestNotFoundException ex, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, "Guest Not Found", ex.getMessage(), "guest-not-found", request);
    }

    @ExceptionHandler({EventAccessDeniedException.class, AccessDeniedException.class})
    public ResponseEntity<ProblemDetail> handleForbidden(RuntimeException ex, HttpServletRequest request) {
        return build(
                HttpStatus.FORBIDDEN,
                "Insufficient Permissions",
                "Caller does not have permission for this operation",
                "access-denied",
                request
        );
    }

    @ExceptionHandler(DuplicateGuestException.class)
    public ResponseEntity<ProblemDetail> handleDuplicateGuest(DuplicateGuestException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "Duplicate Guest", ex.getMessage(), "duplicate-guest", request);
    }

    @ExceptionHandler({DataIntegrityViolationException.class, ObjectOptimisticLockingFailureException.class})
    public ResponseEntity<ProblemDetail> handleConflict(Exception ex, HttpServletRequest request) {
        return build(
                HttpStatus.CONFLICT,
                "Data Conflict",
                "The guest record conflicts with an existing record or concurrent modification",
                "data-conflict",
                request
        );
    }

    @ExceptionHandler(GuestQuotaExceededException.class)
    public ResponseEntity<ProblemDetail> handleQuotaExceeded(
            GuestQuotaExceededException ex,
            HttpServletRequest request
    ) {
        return build(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "Guest Quota Exceeded",
                ex.getMessage(),
                "guest-quota-exceeded",
                request
        );
    }

    @ExceptionHandler({EventServiceUnavailableException.class, CsvImportDisabledException.class})
    public ResponseEntity<ProblemDetail> handleServiceUnavailable(RuntimeException ex, HttpServletRequest request) {
        ProblemDetail problem = problemDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Service Temporarily Unavailable",
                ex.getMessage(),
                "service-unavailable",
                request
        );
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "30")
                .body(problem);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ProblemDetail> handlePayloadTooLarge(
            MaxUploadSizeExceededException ex,
            HttpServletRequest request
    ) {
        return build(
                HttpStatus.CONTENT_TOO_LARGE,
                "CSV File Too Large",
                "Uploaded CSV exceeds maximum allowed file size",
                "csv-too-large",
                request
        );
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(
            MethodArgumentNotValidException ex,
            HttpServletRequest request
    ) {
        ProblemDetail problem = problemDetail(
                HttpStatus.BAD_REQUEST,
                "Validation Failed",
                "One or more request fields failed validation",
                "validation-error",
                request
        );
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.putIfAbsent(fieldError.getField(), fieldError.getDefaultMessage());
        }
        problem.setProperty("errors", fieldErrors);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(problem);
    }

    @ExceptionHandler({
            InvalidCsvException.class,
            IllegalArgumentException.class,
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ProblemDetail> handleBadRequest(Exception ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Invalid Request", ex.getMessage(), "invalid-request", request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        return build(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal Server Error",
                "An unexpected error occurred while processing the request",
                "internal-error",
                request
        );
    }

    private ResponseEntity<ProblemDetail> build(
            HttpStatus status,
            String title,
            String detail,
            String code,
            HttpServletRequest request
    ) {
        return ResponseEntity.status(status).body(problemDetail(status, title, detail, code, request));
    }

    private ProblemDetail problemDetail(
            HttpStatus status,
            String title,
            String detail,
            String code,
            HttpServletRequest request
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setType(URI.create("https://eventflow.example/problems/" + code));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("timestamp", Instant.now().toString());
        return problem;
    }
}
