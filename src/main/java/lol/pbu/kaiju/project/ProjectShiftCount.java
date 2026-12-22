package lol.pbu.kaiju.project;

import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

@Serdeable
public record ProjectShiftCount(
        UUID projectId,
        @Nullable UUID locationId,
        long count
) {
}
