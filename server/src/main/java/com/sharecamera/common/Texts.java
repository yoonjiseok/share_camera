package com.sharecamera.common;

public final class Texts {

    private Texts() {}

    /**
     * Like {@link #requireText}, for a one-line name: no control character and nothing
     * invisible, so that two names that look the same cannot differ unseen. That covers every
     * format character (category Cf: zero-width space and joiners, direction marks, BOM, tag
     * characters) and the Hangul fillers. The zero-width joiner is refused too, and with it
     * the emoji sequences built on it.
     */
    public static String requireName(String raw, int maxLength, String message) {
        String value = requireText(raw, maxLength, message);
        if (value.chars().anyMatch(Character::isISOControl)) {
            throw new ApiException(ErrorCode.VALIDATION, message);
        }
        if (value.codePoints().anyMatch(Texts::isInvisible)) {
            throw new ApiException(ErrorCode.VALIDATION, "보이지 않는 문자는 쓸 수 없어요.");
        }
        return value;
    }

    private static boolean isInvisible(int codePoint) {
        return Character.getType(codePoint) == Character.FORMAT
                || codePoint == 0x3164
                || codePoint == 0x115F
                || codePoint == 0x1160
                || codePoint == 0xFFA0;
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
