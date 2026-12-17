package lol.pbu.kaiju.plan;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum PlanScope {
    UPCOMING,
    PAST,
    ALL
}
