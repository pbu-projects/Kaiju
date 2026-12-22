package lol.pbu.kaiju.moderation;

import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;
import org.jspecify.annotations.Nullable;

import java.time.Duration;

@ConfigurationProperties("kaiju.moderation")
public record ModerationProperties(
        @Bindable(defaultValue = "true") boolean schedulerEnabled,
        @Bindable(defaultValue = "48h") Duration tier1Window,
        @Bindable(defaultValue = "48h") Duration tier2Window,
        @Bindable(defaultValue = "1h") Duration escalationPollInterval,
        @Bindable(defaultValue = "100") int escalationBatchSize,
        @Bindable(defaultValue = "20") int escalationMaxBatches,
        @Nullable ContactRateLimitProperties contactRateLimit
) {
    private static final int MIN_BATCH_SIZE = 1;
    private static final int MAX_BATCH_SIZE = 1000;
    private static final int MIN_MAX_BATCHES = 1;
    private static final int MAX_MAX_BATCHES = 100;

    @ConfigurationInject
    public ModerationProperties {
        tier1Window = tier1Window != null ? tier1Window : Duration.ofHours(48);
        tier2Window = tier2Window != null ? tier2Window : Duration.ofHours(48);
        escalationPollInterval = escalationPollInterval != null ? escalationPollInterval : Duration.ofHours(1);
        contactRateLimit = contactRateLimit != null ? contactRateLimit : ContactRateLimitProperties.defaults();

        requirePositiveDuration(tier1Window, "kaiju.moderation.tier1-window");
        requirePositiveDuration(tier2Window, "kaiju.moderation.tier2-window");
        requirePositiveDuration(escalationPollInterval, "kaiju.moderation.escalation-poll-interval");
        requireRange(escalationBatchSize, MIN_BATCH_SIZE, MAX_BATCH_SIZE, "kaiju.moderation.escalation-batch-size");
        requireRange(escalationMaxBatches, MIN_MAX_BATCHES, MAX_MAX_BATCHES, "kaiju.moderation.escalation-max-batches");
    }

    public static ModerationProperties defaults() {
        return new ModerationProperties(
                true,
                Duration.ofHours(48),
                Duration.ofHours(48),
                Duration.ofHours(1),
                100,
                20,
                ContactRateLimitProperties.defaults()
        );
    }

    private static void requirePositiveDuration(Duration value, String name) {
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive.");
        }
    }

    private static void requireRange(int value, int min, int max, String name) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max + ".");
        }
    }

    @ConfigurationProperties("contact-rate-limit")
    public record ContactRateLimitProperties(
            @Bindable(defaultValue = "true") boolean enabled,
            @Bindable(defaultValue = "60") int maxRequests,
            @Bindable(defaultValue = "60") int windowSeconds,
            @Bindable(defaultValue = "false") boolean trustForwardedHeaders,
            @Bindable(defaultValue = "1") int trustedProxyCount
    ) {
        @ConfigurationInject
        public ContactRateLimitProperties {
            if (maxRequests < 0) {
                throw new IllegalArgumentException("kaiju.moderation.contact-rate-limit.max-requests must not be negative.");
            }
            if (windowSeconds < 0) {
                throw new IllegalArgumentException("kaiju.moderation.contact-rate-limit.window-seconds must not be negative.");
            }
            if (trustForwardedHeaders && trustedProxyCount < 1) {
                throw new IllegalArgumentException(
                        "kaiju.moderation.contact-rate-limit.trusted-proxy-count must be at least 1 when trust-forwarded-headers is true."
                );
            }
        }

        public static ContactRateLimitProperties defaults() {
            return new ContactRateLimitProperties(true, 60, 60, false, 1);
        }
    }
}
