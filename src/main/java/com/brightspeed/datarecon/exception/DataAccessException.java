package com.brightspeed.datarecon.exception;

/** BigQuery rejected, failed, or timed out on the query. Maps to HTTP 502. */
public class DataAccessException extends ApiException {

    public DataAccessException(String message) {
        super(502, "BIGQUERY_ERROR", message);
    }

    public DataAccessException(String message, Throwable cause) {
        super(502, "BIGQUERY_ERROR", message, cause);
    }
}
