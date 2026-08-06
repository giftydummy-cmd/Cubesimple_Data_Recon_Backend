package com.brightspeed.datarecon.exception;

/** The caller sent something we cannot act on. Maps to HTTP 400. */
public class ValidationException extends ApiException {

    public ValidationException(String message) {
        super(400, "INVALID_REQUEST", message);
    }
}
