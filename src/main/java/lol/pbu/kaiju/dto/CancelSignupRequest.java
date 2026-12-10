package lol.pbu.kaiju.dto;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.domain.Location;

/**
 * Request body for cancelling a guest signup using its private management token.
 */
@Serdeable
public record CancelSignupRequest(
        @Nullable
        String token
) {
    public CancelSignupRequest {
        token = Location.normalizeText(token);
    }
}
