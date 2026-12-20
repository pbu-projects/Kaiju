package lol.pbu.kaiju.signup;

import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;

@ConfigurationProperties("kaiju.signup.rate-limit")
public record SignupRateLimitProperties(
        @Bindable(defaultValue = "true") boolean enabled,
        @Bindable(defaultValue = "30") int bookingMaxRequests,
        @Bindable(defaultValue = "60") int manageMaxRequests,
        @Bindable(defaultValue = "10") int resendMaxRequests,
        @Bindable(defaultValue = "60") int windowSeconds,
        @Bindable(defaultValue = "false") boolean trustForwardedHeaders,
        @Bindable(defaultValue = "1") int trustedProxyCount
) {
    @ConfigurationInject
    public SignupRateLimitProperties {
        if (trustForwardedHeaders && trustedProxyCount < 1) {
            throw new IllegalArgumentException(
                    "kaiju.signup.rate-limit.trusted-proxy-count must be at least 1 when trust-forwarded-headers is true."
            );
        }
    }
}
