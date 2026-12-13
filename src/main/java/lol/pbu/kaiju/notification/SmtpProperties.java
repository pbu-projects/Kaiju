package lol.pbu.kaiju.notification;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.bind.annotation.Bindable;
import lol.pbu.kaiju.domain.Location;

@ConfigurationProperties("kaiju.notifications.smtp")
public record SmtpProperties(
        @Bindable(defaultValue = "localhost") String host,
        @Bindable(defaultValue = "1025") int port,
        @Nullable String username,
        @Nullable String password,
        @Bindable(defaultValue = "false") boolean auth,
        @Bindable(defaultValue = "false") boolean starttls,
        @Bindable(defaultValue = "5000") int connectionTimeoutMs,
        @Bindable(defaultValue = "10000") int readTimeoutMs,
        @Bindable(defaultValue = "10000") int writeTimeoutMs
) {
    public SmtpProperties {
        host = Location.normalizeText(host);
        username = Location.normalizeText(username);
        password = password != null && password.isBlank() ? null : password;
    }

    public static SmtpProperties defaults() {
        return new SmtpProperties("localhost", 1025, null, null, false, false, 5000, 10000, 10000);
    }
}
