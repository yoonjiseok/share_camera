package com.sharecamera.config;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.common.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Gives every request an id (in the logging context and the X-Request-Id response header) and
 * writes one line about it when it is done. The line names the route template, never the path
 * as sent: invite codes are secrets. No query string, header or body is logged.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLogFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-Id";
    public static final String HEALTH_PATH = "/health";

    private static final Logger log = LoggerFactory.getLogger(RequestLogFilter.class);
    private static final Pattern SANE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String sent = request.getHeader(HEADER);
        String id = sent != null && SANE_ID.matcher(sent).matches()
                ? sent
                : UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        response.setHeader(HEADER, id);
        MDC.put(ErrorResponse.REQUEST_ID, id);
        long started = System.nanoTime();
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            if (!HEALTH_PATH.equals(request.getRequestURI())) {
                Object userId = request.getAttribute(AuthInterceptor.USER_ID);
                log.info(
                        "{} {} {} {}ms user={}",
                        request.getMethod(),
                        route(request),
                        completed ? response.getStatus() : 500,
                        (System.nanoTime() - started) / 1_000_000,
                        userId == null ? "-" : userId);
            }
            MDC.remove(ErrorResponse.REQUEST_ID);
        }
    }

    /** The matched template; without one (or for the catch-all), the first two path segments. */
    private static String route(HttpServletRequest request) {
        Object template = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (template != null && !"/**".equals(template.toString())) {
            return template.toString();
        }
        String[] parts = request.getRequestURI().split("/", 4);
        StringBuilder path = new StringBuilder();
        for (int i = 1; i < parts.length && i < 3; i++) {
            path.append('/').append(parts[i], 0, Math.min(parts[i].length(), 32));
        }
        return path.isEmpty() ? "/" : path.toString();
    }
}
