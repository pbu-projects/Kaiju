package lol.pbu.kaiju.moderation;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum ContactRoutingTarget {
    REGIONAL_SPECIALIST,
    HQ
}
