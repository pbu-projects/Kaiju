package lol.pbu.kaiju.model;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum PhysicalDemand {
    LOW,
    MODERATE,
    HIGH
}
