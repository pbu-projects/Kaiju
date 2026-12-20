package lol.pbu.kaiju.signup;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public record ResendManagementLinkResponse(String message) {
}
