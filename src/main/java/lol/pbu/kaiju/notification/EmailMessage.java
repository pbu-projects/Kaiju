package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;

public record EmailMessage(
        String recipientEmail,
        String subject,
        String bodyText,
        @Nullable String bodyHtml
) {
}
