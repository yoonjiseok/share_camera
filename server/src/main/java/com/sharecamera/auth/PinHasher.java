package com.sharecamera.auth;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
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
    private final Semaphore places;
    private final Duration wait;

    public PinHasher(AppProperties properties) {
        this.iterations = properties.pin().iterations();
        this.dummy = hash("000000");
        this.places = new Semaphore(properties.pin().maxConcurrentHashes(), true);
        this.wait = properties.pin().hashWait();
    }

    /**
     * Runs a step that computes a hash, at most the configured number of them at once. Call it
     * before taking a database connection, so that waiting here holds none.
     */
    public <T> T limited(Supplier<T> step) {
        boolean acquired;
        try {
            acquired = places.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        if (!acquired) {
            throw new ApiException(ErrorCode.RATE_LIMITED, "지금 요청이 많아요. 잠시 후 다시 시도해 주세요.");
        }
        try {
            return step.get();
        } finally {
            places.release();
        }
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
