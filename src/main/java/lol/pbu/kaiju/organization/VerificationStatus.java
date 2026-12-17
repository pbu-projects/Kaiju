package lol.pbu.kaiju.organization;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum VerificationStatus {
    UNVERIFIED,
    PENDING_REVIEW,
    VERIFIED,
    SUSPENDED,
    REVOKED
}
