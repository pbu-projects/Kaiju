package lol.pbu.kaiju.signup;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum SignupStatus {
    REGISTERED,
    CANCELLED,
    ATTENDED,
    NO_SHOW
}
