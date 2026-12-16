package lol.pbu.kaiju.notification;

import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import lol.pbu.kaiju.domain.Location;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

@ConfigurationProperties("kaiju.notifications")
public record NotificationProperties(
        @Bindable(defaultValue = "false") boolean enabled,
        @Bindable(defaultValue = "noreply@volunteer.monster") String fromAddress,
        @Bindable(defaultValue = "Volunteer Monster") String fromName,
        @Bindable(defaultValue = "http://localhost:8080") String publicBaseUrl,
        @Bindable(defaultValue = "/signups/manage") String managePath,
        @Bindable(defaultValue = "5") int maxAttempts,
        @Bindable(defaultValue = "2m") Duration leaseDuration,
        @Bindable(defaultValue = "8") int maxConcurrentSends,
        @Bindable(defaultValue = "30s") Duration retryPollInterval,
        @Bindable(defaultValue = "24h") Duration cleanupInterval,
        @Bindable(defaultValue = "24h") Duration reminderLeadTime,
        @Bindable(defaultValue = "2h") Duration reminderMinBookingLeadTime,
        @Bindable(defaultValue = "15m") Duration reminderPollInterval,
        @Bindable(defaultValue = "30") int retentionDays,
        SmtpProperties smtp
) {
    @ConfigurationInject
    public NotificationProperties {
        fromAddress = Location.normalizeText(fromAddress);
        fromName = Location.normalizeText(fromName);
        if (fromName == null) {
            fromName = "Volunteer Monster";
        }
        publicBaseUrl = stripTrailingSlashes(Location.normalizeText(publicBaseUrl));
        managePath = normalizeManagePath(Location.normalizeText(managePath));
        leaseDuration = leaseDuration != null ? leaseDuration : Duration.ofMinutes(2);
        retryPollInterval = retryPollInterval != null ? retryPollInterval : Duration.ofSeconds(30);
        cleanupInterval = cleanupInterval != null ? cleanupInterval : Duration.ofHours(24);
        reminderLeadTime = reminderLeadTime != null ? reminderLeadTime : Duration.ofHours(24);
        reminderMinBookingLeadTime = reminderMinBookingLeadTime != null ? reminderMinBookingLeadTime : Duration.ofHours(2);
        reminderPollInterval = reminderPollInterval != null ? reminderPollInterval : Duration.ofMinutes(15);
        smtp = smtp != null ? smtp : SmtpProperties.defaults();

        if (enabled) {
            validateFromAddress(fromAddress);
            validatePublicBaseUrl(publicBaseUrl);
            validateTimingAndRetryConfig(
                    maxAttempts,
                    leaseDuration,
                    maxConcurrentSends,
                    reminderLeadTime,
                    reminderMinBookingLeadTime,
                    retentionDays
            );
            validateSmtpConfig(smtp);
        }
    }

    public String buildManageUrl(String rawToken) {
        String encodedToken = URLEncoder.encode(rawToken, StandardCharsets.UTF_8);
        return publicBaseUrl + managePath + "?token=" + encodedToken;
    }

    public String directoryUrl() {
        return publicBaseUrl + "/projects";
    }

    private static void validateTimingAndRetryConfig(
            int maxAttempts,
            Duration leaseDuration,
            int maxConcurrentSends,
            Duration reminderLeadTime,
            Duration reminderMinBookingLeadTime,
            int retentionDays
    ) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("kaiju.notifications.max-attempts must be at least 1.");
        }
        if (leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("kaiju.notifications.lease-duration must be positive.");
        }
        if (maxConcurrentSends < 1) {
            throw new IllegalArgumentException("kaiju.notifications.max-concurrent-sends must be at least 1.");
        }
        if (reminderMinBookingLeadTime.isNegative()
                || reminderMinBookingLeadTime.compareTo(reminderLeadTime) >= 0) {
            throw new IllegalArgumentException(
                    "kaiju.notifications.reminder-min-booking-lead-time must be non-negative and less than reminder-lead-time."
            );
        }
        if (retentionDays < 1 || Duration.ofDays(retentionDays).compareTo(reminderLeadTime) <= 0) {
            throw new IllegalArgumentException("kaiju.notifications.retention-days must exceed reminder-lead-time.");
        }
    }

    private static void validateSmtpConfig(SmtpProperties smtp) {
        if (smtp.host() == null) {
            throw new IllegalArgumentException("kaiju.notifications.smtp.host is required when notifications are enabled.");
        }
        if (smtp.port() < 1 || smtp.port() > 65535) {
            throw new IllegalArgumentException("kaiju.notifications.smtp.port must be between 1 and 65535.");
        }
        if (smtp.connectionTimeoutMs() <= 0 || smtp.readTimeoutMs() <= 0 || smtp.writeTimeoutMs() <= 0) {
            throw new IllegalArgumentException("SMTP timeouts must be positive milliseconds.");
        }
        if (smtp.auth() && (smtp.username() == null || smtp.password() == null)) {
            throw new IllegalArgumentException("SMTP username and password are required when smtp.auth is true.");
        }
    }

    private static void validateFromAddress(String fromAddress) {
        if (fromAddress == null) {
            throw new IllegalArgumentException("kaiju.notifications.from-address is required when notifications are enabled.");
        }
        String sanitized = EmailTemplateRenderer.sanitizeHeaderText(fromAddress);
        if (sanitized == null || !sanitized.equals(fromAddress)) {
            throw new IllegalArgumentException("kaiju.notifications.from-address must not contain control characters.");
        }
        if (fromAddress.indexOf('<') >= 0 || fromAddress.indexOf('>') >= 0) {
            throw new IllegalArgumentException("kaiju.notifications.from-address must be a bare email address without display-name wrappers.");
        }
        try {
            InternetAddress[] parsed = InternetAddress.parse(fromAddress, true);
            if (parsed.length != 1 || parsed[0].getPersonal() != null) {
                throw new IllegalArgumentException("kaiju.notifications.from-address must be a single bare email address.");
            }
            parsed[0].validate();
        } catch (AddressException e) {
            throw new IllegalArgumentException("kaiju.notifications.from-address is invalid: " + e.getMessage(), e);
        }
    }

    private static void validatePublicBaseUrl(String publicBaseUrl) {
        if (publicBaseUrl == null) {
            throw new IllegalArgumentException("kaiju.notifications.public-base-url is required when notifications are enabled.");
        }
        URI uri;
        try {
            uri = URI.create(publicBaseUrl);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("kaiju.notifications.public-base-url must be a valid http or https URL.", e);
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || host == null
                || host.isBlank()) {
            throw new IllegalArgumentException("kaiju.notifications.public-base-url must use http or https with a valid host.");
        }
    }

    private static String stripTrailingSlashes(String value) {
        if (value == null) {
            return null;
        }
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result.isBlank() ? null : result;
    }

    private static String normalizeManagePath(String value) {
        if (value == null) {
            return "/signups/manage";
        }
        return value.startsWith("/") ? value : "/" + value;
    }
}
