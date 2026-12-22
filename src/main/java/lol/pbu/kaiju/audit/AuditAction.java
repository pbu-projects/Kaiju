package lol.pbu.kaiju.audit;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum AuditAction {
    CREATED,
    APPROVED,
    REJECTED,
    EDITED,
    ESCALATED
}
