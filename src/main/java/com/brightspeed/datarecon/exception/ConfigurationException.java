package com.brightspeed.datarecon.exception;

/**
 * The application is wired up incorrectly (missing project id, wrong column name, unreadable key
 * file). Surfaced as HTTP 500 because the operator, not the caller, has to fix it.
 */
public class ConfigurationException extends ApiException {

    public ConfigurationException(String message) {
        super(500, "CONFIGURATION_ERROR", message);
    }

    public ConfigurationException(String message, Throwable cause) {
        super(500, "CONFIGURATION_ERROR", message, cause);
    }
}
