package com.searchcenter.exception;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest req) {
        ProblemDetail pd = problem(HttpStatus.BAD_REQUEST, "Validation failed", "VALIDATION_ERROR", req);
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
            .map(fe -> Map.of(
                "field", fe.getField(),
                "message", fe.getDefaultMessage() == null ? "invalid" : fe.getDefaultMessage()))
            .toList();
        pd.setProperty("errors", errors);
        return response(pd);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> handleUnreadable(HttpMessageNotReadableException ex, HttpServletRequest req) {
        return response(problem(HttpStatus.BAD_REQUEST, "Malformed request body", "INVALID_REQUEST_BODY", req));
    }

    @ExceptionHandler(InvalidRequestException.class)
    ResponseEntity<ProblemDetail> handleInvalid(InvalidRequestException ex, HttpServletRequest req) {
        return response(problem(HttpStatus.BAD_REQUEST, ex.getMessage(), "INVALID_REQUEST", req));
    }

    @ExceptionHandler({DocumentNotFoundException.class, ReindexJobNotFoundException.class})
    ResponseEntity<ProblemDetail> handleNotFound(RuntimeException ex, HttpServletRequest req) {
        return response(problem(HttpStatus.NOT_FOUND, ex.getMessage(), "NOT_FOUND", req));
    }

    @ExceptionHandler(ReindexConflictException.class)
    ResponseEntity<ProblemDetail> handleConflict(ReindexConflictException ex, HttpServletRequest req) {
        return response(problem(HttpStatus.CONFLICT, ex.getMessage(), "REINDEX_IN_PROGRESS", req));
    }

    @ExceptionHandler(SearchIndexException.class)
    ResponseEntity<ProblemDetail> handleSearch(SearchIndexException ex, HttpServletRequest req) {
        log.warn("Search backend unavailable", ex);
        return response(problem(
            HttpStatus.SERVICE_UNAVAILABLE,
            "Search backend is temporarily unavailable",
            "SEARCH_UNAVAILABLE",
            req));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest req) {
        log.error("Unexpected error", ex);
        return response(problem(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "Internal server error",
            "INTERNAL_ERROR",
            req));
    }

    private ProblemDetail problem(HttpStatus status, String detail, String code, HttpServletRequest req) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(status.getReasonPhrase());
        pd.setInstance(URI.create(req.getRequestURI()));
        pd.setProperty("code", code);
        return pd;
    }

    private ResponseEntity<ProblemDetail> response(ProblemDetail pd) {
        return ResponseEntity.status(pd.getStatus())
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(pd);
    }
}
