package lol.pbu.kaiju.model;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;

import java.time.OffsetDateTime;
import java.util.UUID;

@Introspected
public record ShiftPageRow(
        UUID id,
        boolean isVirtual,
        OffsetDateTime startTime,
        OffsetDateTime endTime,
        @Nullable Integer capacity
) {
}
