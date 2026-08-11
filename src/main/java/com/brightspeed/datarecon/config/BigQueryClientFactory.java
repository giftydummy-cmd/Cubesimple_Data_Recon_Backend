package com.brightspeed.datarecon.config;

import com.brightspeed.datarecon.exception.ConfigurationException;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.BigQueryOptions;
import com.google.cloud.http.HttpTransportOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Builds the {@link AppConfig} and the single {@link BigQuery} client the application uses, as
 * Spring beans. The construction logic is unchanged from the pre-Spring version.
 *
 * <p>Authentication is via a service-account JSON key file. The path comes from
 * {@code bigquery.credentialsPath}, falling back to the standard
 * {@code GOOGLE_APPLICATION_CREDENTIALS} environment variable.
 */
@Configuration
public class BigQueryClientFactory {

    private static final Logger log = LoggerFactory.getLogger(BigQueryClientFactory.class);

    /** Minimum scope needed to run jobs and read table data. */
    private static final List<String> SCOPES = List.of("https://www.googleapis.com/auth/bigquery");

    /**
     * The application's own configuration, with its original resolution precedence
     * (-D system property &gt; environment variable &gt; external file &gt; classpath defaults).
     */
    @Bean
    public AppConfig appConfig() {
        AppConfig config = AppConfig.load();
        log.info("Data Recon backend starting\n{}", config.describe());
        return config;
    }

    @Bean
    public BigQuery bigQuery(AppConfig config) {
        GoogleCredentials credentials = loadCredentials(config.credentialsPath());

        HttpTransportOptions transport = HttpTransportOptions.newBuilder()
                .setConnectTimeout(30_000)
                .setReadTimeout((int) Math.min(config.queryTimeoutMs() + 30_000, Integer.MAX_VALUE))
                .build();

        BigQuery bigQuery = BigQueryOptions.newBuilder()
                .setProjectId(config.projectId())
                .setLocation(config.location())
                .setCredentials(credentials)
                .setTransportOptions(transport)
                .build()
                .getService();

        log.info("BigQuery client initialised for project '{}' in location '{}'",
                config.projectId(), config.location());
        return bigQuery;
    }

    private static GoogleCredentials loadCredentials(String credentialsPath) {
        if (credentialsPath == null || credentialsPath.isBlank()) {
            throw new ConfigurationException("""
                    No service-account key configured. Set 'bigquery.credentialsPath' in \
                    application.properties to the absolute path of your JSON key file, or export \
                    GOOGLE_APPLICATION_CREDENTIALS=<path>. The key needs roles/bigquery.dataViewer \
                    on the dataset and roles/bigquery.jobUser on the project.""");
        }

        Path path = Path.of(credentialsPath);
        if (!Files.isRegularFile(path)) {
            throw new ConfigurationException(
                    "Service-account key file not found at '" + path.toAbsolutePath() + "'. "
                            + "Check 'bigquery.credentialsPath'.");
        }
        if (!Files.isReadable(path)) {
            throw new ConfigurationException(
                    "Service-account key file at '" + path.toAbsolutePath() + "' is not readable by this process.");
        }

        try (InputStream in = Files.newInputStream(path)) {
            GoogleCredentials credentials = ServiceAccountCredentials.fromStream(in).createScoped(SCOPES);
            if (credentials instanceof ServiceAccountCredentials sa) {
                log.info("Authenticating to BigQuery as service account '{}'", sa.getClientEmail());
            }
            return credentials;
        } catch (IOException e) {
            throw new ConfigurationException(
                    "Could not parse the service-account key at '" + path.toAbsolutePath()
                            + "'. Expected a JSON key downloaded from the Google Cloud console "
                            + "(type: service_account).", e);
        }
    }
}
