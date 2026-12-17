package lol.pbu.kaiju.project;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

import java.util.UUID;

@Serdeable
public record ProjectShiftCount(
        UUID projectId,
        @Nullable UUID locationId,
        long count
) {
}
