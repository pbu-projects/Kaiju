package lol.pbu.kaiju.organization;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum OrganizationUserRole {
    ORG_MEMBER,
    ORG_SPONSOR,
    ORG_MANAGER,
    ORG_ADMIN,
    LEAD_ORG_ADMIN;

    public boolean isAdmin() {
        return this == ORG_ADMIN || this == LEAD_ORG_ADMIN;
    }
}
