package com.sharecamera.common;

public final class Texts {

    private Texts() {}

    /** Trims and checks a user-entered name; throws VALIDATION when blank or too long. */
    public static String requireName(String raw, int maxLength, String message) {
        if (raw == null) {
            throw new ApiException(ErrorCode.VALIDATION, message);
        }
        String value = raw.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > maxLength) {
            throw new ApiException(ErrorCode.VALIDATION, message);
        }
        return value;
    }
}
