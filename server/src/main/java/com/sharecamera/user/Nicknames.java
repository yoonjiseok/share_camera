package com.sharecamera.user;

import com.sharecamera.common.Texts;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** How a nickname is stored, and when two count as the same one (CLAUDE.md "닉네임"). */
final class Nicknames {

    static final int MAX_LENGTH = 20;
    private static final Pattern SPACES = Pattern.compile("\\p{IsWhite_Space}+");

    private Nicknames() {}

    /** The stored form: trimmed, each run of spaces (Unicode ones included) one space. */
    static String require(String raw) {
        String message = "닉네임은 1~" + MAX_LENGTH + "자로 입력해 주세요.";
        // Control characters are refused before a tab or line break could pass for a space.
        String value = Texts.requireName(raw, Integer.MAX_VALUE, message);
        return Texts.requireName(collapse(value), MAX_LENGTH, message);
    }

    /** Equal for two nicknames that may not meet in one room: NFC, spacing and case ignored. */
    static String key(String nickname) {
        String composed = Normalizer.normalize(collapse(nickname), Normalizer.Form.NFC);
        // Upper then lower, so that letters with two lower-case forms fold together.
        return composed.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
    }

    private static String collapse(String value) {
        return SPACES.matcher(value).replaceAll(" ").strip();
    }
}
