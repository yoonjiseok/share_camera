package com.sharecamera.common;

import java.security.SecureRandom;
import java.util.UUID;

/** Time-ordered UUID (version 7, RFC 9562): 48-bit unix millis followed by random bits. */
public final class UuidV7 {

    private static final SecureRandom RANDOM = new SecureRandom();

    private UuidV7() {}

    public static UUID generate() {
        return generate(System.currentTimeMillis());
    }

    static UUID generate(long unixMillis) {
        byte[] random = new byte[10];
        RANDOM.nextBytes(random);

        long msb = (unixMillis << 16)
                | 0x7000L
                | ((random[0] & 0x0FL) << 8)
                | (random[1] & 0xFFL);

        long lsb = 0;
        for (int i = 2; i < 10; i++) {
            lsb = (lsb << 8) | (random[i] & 0xFFL);
        }
        lsb = (lsb & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;

        return new UUID(msb, lsb);
    }
}
