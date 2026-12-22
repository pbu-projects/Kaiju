package lol.pbu.kaiju.organization;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum OrganizationEndorsementStatus {
    PENDING,
    APPROVED,
    REJECTED,
    REVOKED
}
