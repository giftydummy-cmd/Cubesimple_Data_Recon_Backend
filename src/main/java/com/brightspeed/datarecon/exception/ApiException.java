package com.brightspeed.datarecon.exception;

/**
 * Base type for every failure that should be reported to the HTTP client as a structured JSON body
 * rather than a stack trace.
 */
public class ApiException extends RuntimeException {

    private final int statusCode;
    private final String code;

    public ApiException(int statusCode, String code, String message) {
        super(message);
        this.statusCode = statusCode;
        this.code = code;
    }

    public ApiException(int statusCode, String code, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.code = code;
    }

    public int statusCode() {
        return statusCode;
    }

    public String code() {
        return code;
    }
}
