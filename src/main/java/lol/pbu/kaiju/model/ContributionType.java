package lol.pbu.kaiju.model;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum ContributionType {
    IN_PERSON,
    REMOTE,
    DONATION,
    GROUP_PROJECT,
    SKILL_BASED,
    EVENT_SUPPORT
}
