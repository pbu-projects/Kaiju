package lol.pbu.kaiju.security;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;
import org.jspecify.annotations.Nullable;

/**
 * Security settings for API token audiences and identity provider role mapping.
 */
@ConfigurationProperties("kaiju.security")
public record SecurityProperties(
        @Nullable String apiAudience,
        @Bindable(defaultValue = "false") boolean allowIdpElevatedRoles
) {
}
