package com.sharecamera.common;

public final class Texts {

    private Texts() {}

    /** Like {@link #requireText}, for a one-line name: no control character at all. */
    public static String requireName(String raw, int maxLength, String message) {
        String value = requireText(raw, maxLength, message);
        if (value.chars().anyMatch(Character::isISOControl)) {
            throw new ApiException(ErrorCode.VALIDATION, message);
        }
        return value;
    }

    /**
     * Trims and checks user-entered text; throws VALIDATION when blank or too long, or when it
     * holds a NUL character, which the database cannot store.
     */
    public static String requireText(String raw, int maxLength, String message) {
        if (raw == null) {
            throw new ApiException(ErrorCode.VALIDATION, message);
        }
        String value = raw.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > maxLength || value.indexOf(0) >= 0) {
            throw new ApiException(ErrorCode.VALIDATION, message);
        }
        return value;
    }
}
