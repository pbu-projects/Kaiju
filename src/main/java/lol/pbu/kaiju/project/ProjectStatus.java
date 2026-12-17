package lol.pbu.kaiju.project;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum ProjectStatus {
    DRAFT,
    PENDING,
    PENDING_UPDATE,
    ACTIVE,
    FLAGGED,
    REJECTED
}