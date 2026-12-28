package com.searchcenter.exception;

public class ReindexJobNotFoundException extends RuntimeException {
    public ReindexJobNotFoundException(String message) {
        super(message);
    }

    public ReindexJobNotFoundException(String message, Throwable cause) {
        super(message, cause);
    }
}
