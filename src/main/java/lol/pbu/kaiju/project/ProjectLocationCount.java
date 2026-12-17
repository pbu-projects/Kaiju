package lol.pbu.kaiju.project;

import io.micronaut.serde.annotation.Serdeable;

import java.util.UUID;

@Serdeable
public record ProjectLocationCount(
        UUID projectId,
        long count
) {
}
