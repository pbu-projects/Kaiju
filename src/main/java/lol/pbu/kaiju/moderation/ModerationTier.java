package lol.pbu.kaiju.moderation;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum ModerationTier {
    TIER_1,
    TIER_2,
    HQ
}
