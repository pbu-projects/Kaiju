package lol.pbu.kaiju.shift;

import io.micronaut.core.annotation.Introspected;
import org.jspecify.annotations.Nullable;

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
