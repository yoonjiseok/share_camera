package com.sharecamera.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.MDC;

/**
 * @param requestId the id of the request, as in its X-Request-Id header and the server's log
 */
public record ErrorResponse(String code, String message, @JsonInclude(JsonInclude.Include.NON_NULL) String requestId) {

    /** The logging context key of the request id. */
    public static final String REQUEST_ID = "requestId";

    public ErrorResponse(String code, String message) {
        this(code, message, MDC.get(REQUEST_ID));
    }
}
