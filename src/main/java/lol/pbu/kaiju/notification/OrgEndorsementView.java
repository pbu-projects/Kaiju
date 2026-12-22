package lol.pbu.kaiju.notification;

import org.jspecify.annotations.Nullable;

public record OrgEndorsementView(
        String organizationName,
        String previousStatusLabel,
        String newStatusLabel,
        @Nullable String reason,
        String directoryUrl
) {
}
