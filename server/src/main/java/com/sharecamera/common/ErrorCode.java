package com.sharecamera.common;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED),
    FORBIDDEN(HttpStatus.FORBIDDEN),
    KICKED_FROM_ROOM(HttpStatus.FORBIDDEN),
    NOT_FOUND(HttpStatus.NOT_FOUND),
    VALIDATION(HttpStatus.BAD_REQUEST),
    ROOM_FULL(HttpStatus.CONFLICT),
    NICKNAME_TAKEN(HttpStatus.CONFLICT),
    INVITE_INVALID(HttpStatus.GONE),
    /** The creator deleted the room; only its members of then are told. */
    ROOM_DELETED(HttpStatus.GONE),
    GATHERING_ALREADY_OPEN(HttpStatus.CONFLICT),
    AGE_NOT_CONFIRMED(HttpStatus.FORBIDDEN),
    PHOTO_LOCKED(HttpStatus.FORBIDDEN),
    GATHERING_CLOSED(HttpStatus.CONFLICT),
    UPLOAD_INCOMPLETE(HttpStatus.CONFLICT),
    /** The upload being completed was taken out: it must not be started again by itself. */
    PHOTO_REMOVED(HttpStatus.GONE),
    KAKAO_REQUIRED(HttpStatus.FORBIDDEN),
    KAKAO_ALREADY_LINKED(HttpStatus.CONFLICT),
    UPLOAD_NOT_OPEN_YET(HttpStatus.CONFLICT),
    UPLOAD_PERIOD_OVER(HttpStatus.CONFLICT),
    ROOM_PHOTO_CAP(HttpStatus.CONFLICT),
    UPLOADER_PHOTO_CAP(HttpStatus.CONFLICT),
    /** Videos are taken in prepaid rooms only. */
    VIDEO_NOT_ALLOWED(HttpStatus.CONFLICT),
    VIDEO_TOO_LONG(HttpStatus.BAD_REQUEST),
    VIDEO_TOO_LARGE(HttpStatus.BAD_REQUEST),
    VIDEO_TYPE_NOT_SUPPORTED(HttpStatus.BAD_REQUEST),
    VIDEO_UPLOADER_CAP(HttpStatus.CONFLICT),
    VIDEO_ROOM_CAP(HttpStatus.CONFLICT),
    /** The parts uploaded so far are gone: starting the same video again makes a new upload. */
    UPLOAD_RESTART_REQUIRED(HttpStatus.CONFLICT),
    PREPAID_GATHERING_FIXED(HttpStatus.CONFLICT),
    PLAN_CHANGE_NOT_ALLOWED(HttpStatus.CONFLICT),
    ALREADY_SUBSCRIBED(HttpStatus.CONFLICT),
    EVENT_DATE_LOCKED(HttpStatus.CONFLICT),
    SUBSCRIPTION_ACTIVE(HttpStatus.CONFLICT),
    PAYMENT_AMOUNT_MISMATCH(HttpStatus.CONFLICT),
    REFUND_NOT_ALLOWED(HttpStatus.CONFLICT),
    /** The refresh token was exchanged a moment ago; the same request succeeds shortly. */
    REFRESH_RETRY(HttpStatus.UNAUTHORIZED),
    FREE_ROOM_DAILY_LIMIT(HttpStatus.CONFLICT),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS),
    /** The database or the storage did not answer in time; the same request may succeed shortly. */
    TEMPORARILY_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE),
    INTERNAL(HttpStatus.INTERNAL_SERVER_ERROR);

    private final HttpStatus status;

    ErrorCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
