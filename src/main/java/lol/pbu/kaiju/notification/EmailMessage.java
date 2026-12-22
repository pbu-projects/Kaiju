package lol.pbu.kaiju.notification;

import org.jspecify.annotations.Nullable;

public record EmailMessage(
        String recipientEmail,
        String subject,
        String bodyText,
        @Nullable String bodyHtml
) {
}
