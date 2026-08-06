package com.brightspeed.datarecon.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Uniform error body. The frontend reads {@code error} directly, so the text is written for a
 * human operator rather than for a log parser.
 *
 * @param error  the message to show
 * @param code   stable machine-readable code (INVALID_REQUEST, BIGQUERY_ERROR, ...)
 * @param detail optional extra context, e.g. the underlying BigQuery reason
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorResponse(String error, String code, String detail) {

    public static ErrorResponse of(String error, String code) {
        return new ErrorResponse(error, code, null);
    }
}
