package com.brightspeed.datarecon.integration;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.exception.IntegrationException;
import com.brightspeed.datarecon.exception.ValidationException;
import com.brightspeed.datarecon.util.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * The one place that talks to ServiceNow.
 *
 * <p>It calls the {@code om_c360_sync} scripted REST resource, which takes the account number as
 * the last path segment and, on the ServiceNow side, kicks off the flow that rewrites the C360
 * account status to match OM:
 *
 * <pre>POST {baseUrl}/api/fobr/data_recon/om_c360_sync/{ban}</pre>
 *
 * <p>Basic credentials are attached to the request directly rather than through an
 * {@link java.net.Authenticator}, because the JDK client only supplies those <em>after</em> a
 * challenge and ServiceNow answers an unauthenticated POST with a 401 that carries no usable
 * {@code WWW-Authenticate} header — the retry would never happen.
 */
@Component
public class ServiceNowClient {

    private static final Logger log = LoggerFactory.getLogger(ServiceNowClient.class);

    /**
     * The BAN goes straight into the URL path, so it is whitelisted rather than escaped: anything
     * outside this set could change which resource is addressed. Real BANs are digits, sometimes
     * with a {@code BAN-} prefix.
     */
    private static final Pattern SAFE_BAN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    /** Enough of the response to diagnose a failure without pasting a whole error page into a log. */
    private static final int MAX_BODY_CHARS = 2000;

    /** The resource takes its input from the URL path; the body exists only to carry a media type. */
    private static final String EMPTY_JSON_BODY = "{}";

    private final AppConfig config;
    private final HttpClient http;

    public ServiceNowClient(AppConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                // ServiceNow instances redirect to a login page when the session is not accepted;
                // following that would turn a 401 into a misleading 200 carrying HTML.
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** @return true when this deployment has an instance and credentials to call. */
    public boolean available() {
        return config.serviceNowConfigured();
    }

    /**
     * Triggers the OM to C360 account-status sync flow for one account.
     *
     * @return the instance's reply, successful or not — transport failures throw instead
     * @throws IntegrationException the instance is unreachable, timed out, or not configured
     * @throws ValidationException  the BAN is not safe to place in a URL path
     */
    public ServiceNowResponse triggerOmC360Sync(String ban) {
        if (!available()) {
            throw IntegrationException.notConfigured(
                    "ServiceNow is not configured on this backend, so the OM to C360 sync cannot be "
                            + "triggered. Set servicenow.baseUrl, servicenow.username and "
                            + "servicenow.password in application.properties.");
        }
        if (ban == null || !SAFE_BAN.matcher(ban).matches()) {
            throw new ValidationException("BAN '" + ban + "' is not a valid account number. Expected 1-64 "
                    + "characters from A-Z, a-z, 0-9, dot, dash or underscore.");
        }

        String url = config.serviceNowSyncUrl(ban);
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new IntegrationException("ServiceNow URL '" + url + "' is not valid. Check "
                    + "servicenow.baseUrl and servicenow.syncPath.", e);
        }

        HttpRequest request = HttpRequest.newBuilder(uri)
                // The BAN in the path is the whole input, so the body is an empty JSON object.
                // It cannot be omitted: without a supported Content-Type the instance answers 415
                // ("Invalid content-type. Supported request media types for this service are ...").
                .POST(HttpRequest.BodyPublishers.ofString(EMPTY_JSON_BODY, StandardCharsets.UTF_8))
                .header("Authorization", basicAuthHeader())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .timeout(Duration.ofMillis(config.serviceNowTimeoutMs()))
                .build();

        log.info("Triggering ServiceNow OM->C360 sync for BAN {} at {}", ban, url);
        long started = System.nanoTime();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;

            ServiceNowResponse parsed = parse(response.statusCode(), response.body(), elapsedMs, url);
            if (parsed.successful()) {
                log.info("ServiceNow accepted the sync for BAN {} ({} in {} ms): {}",
                        ban, response.statusCode(), elapsedMs, parsed.flowMessage());
            } else {
                log.warn("ServiceNow did not start the sync for BAN {}: HTTP {} in {} ms - {}",
                        ban, response.statusCode(), elapsedMs, parsed.body());
            }
            return parsed;

        } catch (java.net.http.HttpTimeoutException e) {
            throw new IntegrationException("ServiceNow did not respond within "
                    + (config.serviceNowTimeoutMs() / 1000) + "s for BAN " + ban
                    + ". Raise servicenow.timeoutSeconds if the flow is genuinely this slow.", e);
        } catch (IOException e) {
            throw new IntegrationException("Could not reach ServiceNow at " + url + " (" + e.getMessage()
                    + "). Check network access to the instance and servicenow.baseUrl.", e);
        } catch (InterruptedException e) {
            // Restore the flag so an outer shutdown can still observe the interruption.
            Thread.currentThread().interrupt();
            throw new IntegrationException("The ServiceNow call for BAN " + ban
                    + " was interrupted before it completed.", e);
        }
    }

    /**
     * Reads ServiceNow's {@code {"result":{...}}} envelope, falling back to the raw body when the
     * instance answers with something else — an HTML login page, or the
     * {@code {"error":{...},"status":"failure"}} shape it uses for protocol-level rejections.
     * A body we cannot parse is never fatal here: the HTTP status still decides.
     */
    private static ServiceNowResponse parse(int statusCode, String rawBody, long elapsedMs, String url) {
        String body = truncate(rawBody);
        try {
            JsonNode root = JsonUtil.mapper().readTree(rawBody == null ? "" : rawBody);
            JsonNode result = root.path("result");

            // "failure" appears at the root on protocol errors and inside result on flow errors.
            String flowStatus = text(result.path("status"));
            if (flowStatus == null) {
                flowStatus = text(root.path("status"));
            }
            String flowMessage = text(result.path("message"));
            if (flowMessage == null) {
                flowMessage = text(root.path("error").path("message"));
            }

            return new ServiceNowResponse(statusCode, flowStatus, flowMessage,
                    text(result.path("order_id")), text(result.path("order_status")),
                    body, elapsedMs, url);

        } catch (JsonProcessingException e) {
            log.debug("ServiceNow reply was not JSON ({}), keeping the raw body", e.getOriginalMessage());
            return new ServiceNowResponse(statusCode, null, null, null, null, body, elapsedMs, url);
        }
    }

    private static String text(JsonNode node) {
        return node.isMissingNode() || node.isNull() || node.asText().isBlank() ? null : node.asText();
    }

    /**
     * Turns a rejected call into the sentence an operator can act on. Covers both failure modes:
     * an HTTP-level refusal (bad credentials, wrong path) and a reply whose body reports that the
     * flow itself did not start.
     *
     * <p>When the resource ran and explained itself — the instance answers 404 with
     * {@code {"result":{"status":"error","message":"No order found for BAN: ..."}}} for an account
     * it does not carry — that message <em>is</em> the answer, and a hint about checking
     * {@code servicenow.syncPath} would send the operator after a problem that does not exist. So
     * ServiceNow's own wording leads, and the wiring hint is appended only for the statuses where
     * the wiring really could be at fault and its message is typically generic.
     */
    public String explain(ServiceNowResponse response) {
        String reported = response.flowMessage();
        String hint = wiringHint(response);

        if (reported != null) {
            return switch (response.statusCode()) {
                case 401, 403, 405, 429 -> "ServiceNow rejected the sync: " + reported + " " + hint;
                default -> "ServiceNow did not start the sync: " + reported;
            };
        }
        return response.body().isBlank() ? hint : hint + " Response: " + response.body();
    }

    /** What an operator would have to change, per HTTP status, when ServiceNow says nothing useful. */
    private static String wiringHint(ServiceNowResponse response) {
        return switch (response.statusCode()) {
            case 401 -> "ServiceNow rejected the credentials (401). Check servicenow.username and "
                    + "servicenow.password, and that the account is not locked out.";
            case 403 -> "ServiceNow accepted the credentials but refused the operation (403). The user "
                    + "needs access to the data_recon scripted REST API.";
            case 404 -> "ServiceNow has no resource at " + response.url() + " (404). Check "
                    + "servicenow.syncPath against the scripted REST API's resource path.";
            case 405 -> "ServiceNow does not allow POST on " + response.url() + " (405).";
            case 415 -> "ServiceNow refused the request media type (415).";
            case 429 -> "ServiceNow is rate-limiting this instance (429). Retry shortly.";
            default -> response.statusCode() >= 500
                    ? "ServiceNow failed while running the flow (" + response.statusCode() + ")."
                    : "ServiceNow returned HTTP " + response.statusCode() + ".";
        };
    }

    private String basicAuthHeader() {
        String raw = config.serviceNowUsername() + ":" + config.serviceNowPassword();
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static String truncate(String body) {
        if (body == null) {
            return "";
        }
        String trimmed = body.trim();
        return trimmed.length() <= MAX_BODY_CHARS
                ? trimmed
                : trimmed.substring(0, MAX_BODY_CHARS) + "… (truncated)";
    }
}
