package com.sharecamera.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.ErrorResponse;
import com.sharecamera.common.RateLimiter;
import com.sharecamera.config.AppProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.RequestPath;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * The only way into "/admin/**". It is a filter, not an interceptor, so that a caller without
 * the token cannot even learn that the API is there: everything answers like an unknown path,
 * wrong methods included. The path is matched the way the handler mapping matches it, so no
 * other spelling of it gets past.
 *
 * <p>The API is for the machine itself. Our reverse proxy does not forward it; as a second
 * lock, a request that carries X-Forwarded-For (as everything through a proxy does) is refused.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class AdminFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AdminFilter.class);
    private static final PathPattern ADMIN = PathPatternParser.defaultInstance.parse("/admin/**");
    private static final String BEARER = "Bearer ";
    private static final int MIN_TOKEN_LENGTH = 32;

    /** Null while the API is off. */
    private final byte[] token;

    private final AppProperties.Rule failures;
    private final RateLimiter rateLimiter;
    private final ObjectMapper objectMapper;

    public AdminFilter(AppProperties properties, RateLimiter rateLimiter, ObjectMapper objectMapper) {
        String configured = properties.admin().token() == null ? "" : properties.admin().token().strip();
        boolean enabled = configured.length() >= MIN_TOKEN_LENGTH;
        if (!enabled && !configured.isEmpty()) {
            log.warn("ADMIN_TOKEN is shorter than {} characters: the admin API stays off", MIN_TOKEN_LENGTH);
        }
        this.token = enabled ? configured.getBytes(StandardCharsets.UTF_8) : null;
        this.failures = properties.admin().failures();
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !ADMIN.matches(RequestPath.parse(request.getRequestURI(), request.getContextPath())
                .pathWithinApplication());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!allowed(request)) {
            response.setStatus(ErrorCode.NOT_FOUND.status().value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter()
                    .write(objectMapper.writeValueAsString(
                            new ErrorResponse(ErrorCode.NOT_FOUND.name(), "찾을 수 없어요.")));
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean allowed(HttpServletRequest request) {
        if (token == null || request.getHeader("X-Forwarded-For") != null) {
            return false;
        }
        String address = request.getRemoteAddr();
        // Over the limit even the right token waits, or the limit would not slow a guesser.
        if (rateLimiter.adminBlocked(address, failures)) {
            return false;
        }
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null
                && header.startsWith(BEARER)
                // Constant time for tokens of the right length.
                && MessageDigest.isEqual(
                        header.substring(BEARER.length()).getBytes(StandardCharsets.UTF_8), token)) {
            return true;
        }
        rateLimiter.adminFailed(address, failures);
        return false;
    }
}
