package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Creator;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

public record ProjectCancelledView(
        String projectTitle,
        String organizationName,
        @Nullable String organizationWebsiteUrl,
        @Nullable String customMessage,
        String messageHeading,
        String directoryUrl
) {
    public static final String DEFAULT_MESSAGE_HEADING = "Message from the organizer:";

    @Creator
    public ProjectCancelledView {
        messageHeading = Objects.requireNonNullElse(
                EmailTemplateRenderer.sanitizeHeaderText(messageHeading),
                DEFAULT_MESSAGE_HEADING
        );
    }

    public ProjectCancelledView(
            String projectTitle,
            String organizationName,
            @Nullable String organizationWebsiteUrl,
            @Nullable String customMessage,
            String directoryUrl
    ) {
        this(
                projectTitle,
                organizationName,
                organizationWebsiteUrl,
                customMessage,
                DEFAULT_MESSAGE_HEADING,
                directoryUrl
        );
    }
}
