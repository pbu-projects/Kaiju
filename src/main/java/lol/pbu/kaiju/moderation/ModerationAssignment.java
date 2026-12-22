package lol.pbu.kaiju.moderation;

import lol.pbu.kaiju.region.AdministrativeRegion;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;

public record ModerationAssignment(
        @Nullable AdministrativeRegion managingRegion,
        ModerationTier tier,
        @Nullable OffsetDateTime escalationDeadlineAt
) {
}
