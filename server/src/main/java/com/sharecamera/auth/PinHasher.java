package com.sharecamera.auth;

import com.sharecamera.config.AppProperties;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.stereotype.Component;

/**
 * Slow, salted hashing of the 6-digit password. The stored value carries its parameters
 * ({@code pbkdf2-sha256$iterations$salt$hash}), so the iteration count can be raised without
 * breaking passwords already stored.
 */
@Component
public class PinHasher {

    private static final String SCHEME = "pbkdf2-sha256";
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final int iterations;
    private final String dummy;

    public PinHasher(AppProperties properties) {
        this.iterations = properties.pin().iterations();
        this.dummy = hash("000000");
    }

    public String hash(String pin) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        Base64.Encoder base64 = Base64.getEncoder();
        return String.join(
                "$",
                SCHEME,
                Integer.toString(iterations),
                base64.encodeToString(salt),
                base64.encodeToString(derive(pin, salt, iterations, HASH_BYTES)));
    }

    public boolean matches(String pin, String stored) {
        String[] parts = stored.split("\\$");
        if (parts.length != 4 || !SCHEME.equals(parts[0])) {
            throw new IllegalStateException("Unknown password hash format");
        }
        byte[] expected = Base64.getDecoder().decode(parts[3]);
        byte[] actual = derive(
                pin, Base64.getDecoder().decode(parts[2]), Integer.parseInt(parts[1]), expected.length);
        return MessageDigest.isEqual(expected, actual);
    }

    /** Spends the time of one check when there is nothing to compare with. */
    public void matchNothing(String pin) {
        matches(pin, dummy);
    }

    private static byte[] derive(String pin, byte[] salt, int iterations, int length) {
        PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, iterations, length * 8);
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException(e);
        } finally {
            spec.clearPassword();
        }
    }
}
