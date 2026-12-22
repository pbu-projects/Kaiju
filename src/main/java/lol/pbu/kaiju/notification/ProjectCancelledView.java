package lol.pbu.kaiju.notification;

import org.jspecify.annotations.Nullable;

public record ProjectCancelledView(
        String projectTitle,
        String organizationName,
        @Nullable String organizationWebsiteUrl,
        @Nullable String customMessage,
        String directoryUrl
) {
}
