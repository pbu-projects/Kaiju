package lol.pbu.kaiju.notification;

import io.micronaut.core.annotation.Nullable;

public record OrgEndorsementView(
        String organizationName,
        String previousStatusLabel,
        String newStatusLabel,
        @Nullable String reason,
        String directoryUrl
) {
}
