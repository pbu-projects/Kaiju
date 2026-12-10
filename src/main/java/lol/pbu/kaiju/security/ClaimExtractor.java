package lol.pbu.kaiju.security;

import lol.pbu.kaiju.domain.User;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class ClaimExtractor {

    static final int MAX_ISSUER_LENGTH = 512;
    static final int MAX_SUBJECT_LENGTH = 255;

    private ClaimExtractor() {
    }

    static Optional<String> extractTextClaim(@Nullable Object rawValue, int maxLength) {
        if (!(rawValue instanceof String value)) {
            return Optional.empty();
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > maxLength) {
            return Optional.empty();
        }
        return Optional.of(trimmed);
    }

    public static boolean isEmailVerified(@Nullable Object emailVerifiedObj) {
        return Boolean.TRUE.equals(emailVerifiedObj)
                || (emailVerifiedObj instanceof String s && "true".equalsIgnoreCase(s.trim()));
    }

    static List<String> buildRoleClaims(User user) {
        List<String> roles = new ArrayList<>();
        roles.add(user.role().name());
        user.role().getPermissions().stream()
                .map(Permission::getClaim)
                .forEach(roles::add);
        return roles;
    }
}
