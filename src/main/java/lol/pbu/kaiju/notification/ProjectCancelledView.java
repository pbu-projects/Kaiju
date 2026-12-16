package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;

public record ProjectCancelledView(
        String projectTitle,
        String organizationName,
        @Nullable String organizationWebsiteUrl,
        @Nullable String customMessage,
        String directoryUrl
) {
}
