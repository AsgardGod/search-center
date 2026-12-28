package com.searchcenter.exception;

public class ReindexConflictException extends RuntimeException {
    public ReindexConflictException(String message) {
        super(message);
    }

    public ReindexConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
