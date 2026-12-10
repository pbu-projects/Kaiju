package lol.pbu.kaiju.service;

import jakarta.inject.Singleton;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Creates and hashes private tokens used to view or cancel guest shift signups.
 */
@Singleton
public class ManagementTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder TOKEN_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final int TOKEN_BYTE_LENGTH = 32;

    /**
     * Generates a random 43-character URL-safe management token.
     *
     * @return the raw management token
     */
    public String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTE_LENGTH];
        RANDOM.nextBytes(bytes);
        return TOKEN_ENCODER.encodeToString(bytes);
    }

    /**
     * Hashes a raw management token using SHA-256 and returns lowercase hex text.
     *
     * @param rawToken the raw management token
     * @return the 64-character lowercase hex digest
     */
    public String hashToken(String rawToken) {
        Objects.requireNonNull(rawToken, "Management token must not be null.");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashedBytes = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashedBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable.", e);
        }
    }
}
