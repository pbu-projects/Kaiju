package lol.pbu.kaiju.security;

import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;
import lol.pbu.kaiju.shared.Text;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Settings for stateless browser CSRF checks.
 */
@ConfigurationProperties("kaiju.security.csrf")
public record CsrfProperties(
        @Bindable(defaultValue = "true") boolean enabled,
        @NonNull Set<String> trustedOrigins
) {

    @ConfigurationInject
    public CsrfProperties(
            @Bindable(defaultValue = "true") boolean enabled,
            @Nullable Set<String> trustedOrigins
    ) {
        this.enabled = enabled;
        this.trustedOrigins = normalizeTrustedOrigins(trustedOrigins);
    }

    private static Set<String> normalizeTrustedOrigins(@Nullable Set<String> rawOrigins) {
        if (rawOrigins == null || rawOrigins.isEmpty()) {
            return Set.of();
        }
        return rawOrigins.stream()
                .map(Text::normalize)
                .filter(Objects::nonNull)
                .map(CsrfProperties::requireValidOrigin)
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String requireValidOrigin(String rawOrigin) {
        String parsed = Origins.parseOrigin(rawOrigin);
        if (parsed == null) {
            throw new IllegalArgumentException(
                    "Invalid kaiju.security.csrf.trusted-origins entry '" + rawOrigin
                            + "'. Origins must use http or https with a host and optional port, and no path, query, fragment, or userinfo."
            );
        }
        return parsed;
    }
}
