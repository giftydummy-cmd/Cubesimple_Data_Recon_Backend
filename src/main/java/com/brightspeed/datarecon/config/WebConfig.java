package com.brightspeed.datarecon.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Web-layer wiring that used to live in {@code HttpServerFactory} and {@code HttpUtil}:
 * <ul>
 *   <li>CORS, driven by {@code cors.allowedOrigins} exactly as before (default {@code *});</li>
 *   <li>serving the built frontend from {@code static.dir} with a single-page-app fallback to
 *       {@code index.html}, only when the directory exists.</li>
 * </ul>
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(WebConfig.class);

    private final AppConfig config;

    public WebConfig(AppConfig config) {
        this.config = config;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOrigins(config.corsAllowedOrigins().toArray(String[]::new))
                .allowedMethods("GET", "POST", "OPTIONS")
                .allowedHeaders("Content-Type", "Accept")
                .maxAge(600);
    }

    /**
     * The resource handler never sees the bare "/" path, so map it explicitly: to the frontend's
     * index.html when a build exists, otherwise to Swagger UI — in API-only mode the API explorer
     * is a more useful landing page than a 404.
     */
    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        if (Files.isDirectory(Path.of(config.staticDir()).toAbsolutePath().normalize())) {
            registry.addViewController("/").setViewName("forward:/index.html");
        } else {
            registry.addRedirectViewController("/", "/swagger-ui.html");
        }
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path staticRoot = Path.of(config.staticDir()).toAbsolutePath().normalize();
        if (!Files.isDirectory(staticRoot)) {
            log.info("No frontend build at {} — API-only mode (use the Vite dev server at :5173)", staticRoot);
            return;
        }

        log.info("Serving the frontend build from {}", staticRoot);
        registry.addResourceHandler("/**")
                .addResourceLocations(staticRoot.toUri().toString())
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
                    // Single-page-app fallback: unknown paths render index.html.
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        Resource requested = super.getResource(resourcePath, location);
                        if (requested != null) {
                            return requested;
                        }
                        Resource index = location.createRelative("index.html");
                        return index.exists() && index.isReadable() ? index : null;
                    }
                });
    }
}
