package com.brightspeed.datarecon.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Swagger / OpenAPI metadata. The interactive UI is served at {@code /swagger-ui.html}. */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI dataReconOpenApi(AppConfig config) {
        return new OpenAPI().info(new Info()
                .title("Data Recon Backend API")
                .version("1.0.0")
                .description("BigQuery reconciliation API. Checks BANs against "
                        + config.projectId() + "." + config.dataset() + "." + config.table()
                        + " for product ID, feature code state and feature code mismatches, and "
                        + "returns only the rows that raise at least one of them."));
    }
}
