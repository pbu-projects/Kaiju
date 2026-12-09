package lol.pbu.kaiju.model;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum SignupStatus {
    REGISTERED,
    CANCELLED,
    ATTENDED,
    NO_SHOW
}
