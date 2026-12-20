package lol.pbu.kaiju.signup;

import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;

import java.time.Duration;

@ConfigurationProperties("kaiju.signup.resend")
public record SignupResendProperties(
        @Bindable(defaultValue = "15m") Duration cooldown,
        @Bindable(defaultValue = "5") int dailyCapPerEmail,
        @Bindable(defaultValue = "24h") Duration recoveryTokenTtl
) {
    @ConfigurationInject
    public SignupResendProperties {
        cooldown = cooldown != null ? cooldown : Duration.ofMinutes(15);
        recoveryTokenTtl = recoveryTokenTtl != null ? recoveryTokenTtl : Duration.ofHours(24);
        if (cooldown.isZero() || cooldown.isNegative()) {
            throw new IllegalArgumentException("kaiju.signup.resend.cooldown must be positive.");
        }
        if (dailyCapPerEmail < 1) {
            throw new IllegalArgumentException("kaiju.signup.resend.daily-cap-per-email must be at least 1.");
        }
        if (recoveryTokenTtl.isZero() || recoveryTokenTtl.isNegative()) {
            throw new IllegalArgumentException("kaiju.signup.resend.recovery-token-ttl must be positive.");
        }
    }
}
