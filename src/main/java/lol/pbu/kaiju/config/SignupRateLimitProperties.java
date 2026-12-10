package lol.pbu.kaiju.config;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;

@ConfigurationProperties("kaiju.signup.rate-limit")
public record SignupRateLimitProperties(
        @Bindable(defaultValue = "true") boolean enabled,
        @Bindable(defaultValue = "30") int bookingMaxRequests,
        @Bindable(defaultValue = "60") int manageMaxRequests,
        @Bindable(defaultValue = "60") int windowSeconds,
        @Bindable(defaultValue = "false") boolean trustForwardedHeaders,
        @Bindable(defaultValue = "1") int trustedProxyCount
) {
}
