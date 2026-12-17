package lol.pbu.kaiju.project;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum AvailabilityUnit {
    SPOT,
    SLOT,
    ITEM,
    HOURS
}
