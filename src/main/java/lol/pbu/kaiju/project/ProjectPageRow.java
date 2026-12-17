package lol.pbu.kaiju.project;

import io.micronaut.core.annotation.Introspected;

import java.time.OffsetDateTime;
import java.util.UUID;

@Introspected
public record ProjectPageRow(
        UUID id,
        String title,
        String description,
        ProjectType projectType,
        ProjectStatus status,
        OffsetDateTime createdAt
) {
}
