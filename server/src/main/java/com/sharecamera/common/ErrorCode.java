package com.sharecamera.common;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED),
    FORBIDDEN(HttpStatus.FORBIDDEN),
    NOT_FOUND(HttpStatus.NOT_FOUND),
    VALIDATION(HttpStatus.BAD_REQUEST),
    ROOM_FULL(HttpStatus.CONFLICT),
    INVITE_INVALID(HttpStatus.GONE),
    GATHERING_ALREADY_OPEN(HttpStatus.CONFLICT),
    AGE_NOT_CONFIRMED(HttpStatus.FORBIDDEN),
    PHOTO_LOCKED(HttpStatus.FORBIDDEN),
    GATHERING_CLOSED(HttpStatus.CONFLICT),
    UPLOAD_INCOMPLETE(HttpStatus.CONFLICT),
    ALREADY_SUBSCRIBED_ELSEWHERE(HttpStatus.CONFLICT),
    INTERNAL(HttpStatus.INTERNAL_SERVER_ERROR);

    private final HttpStatus status;

    ErrorCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
