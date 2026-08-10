package com.brightspeed.datarecon.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

/**
 * Preserves two behaviours of the old {@code BaseHandler}/{@code HttpUtil} for the API endpoints:
 * the one-line access log ({@code POST /check-bans -> 200 (312 ms)}) and the
 * {@code Cache-Control: no-store} response header.
 */
@Component
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    private static final Set<String> API_PATHS = Set.of(
            "/check-bans", "/api/check-bans", "/health", "/api/health");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!API_PATHS.contains(request.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }

        long started = System.nanoTime();
        response.setHeader("Cache-Control", "no-store");
        try {
            chain.doFilter(request, response);
        } finally {
            long ms = (System.nanoTime() - started) / 1_000_000L;
            log.info("{} {} -> {} ({} ms)", request.getMethod(), request.getRequestURI(),
                    response.getStatus(), ms);
        }
    }
}
