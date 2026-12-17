package lol.pbu.kaiju.signup;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.shared.Text;

/**
 * Request body for cancelling a guest signup using its private management token.
 */
@Serdeable
public record CancelSignupRequest(
        @Nullable
        String token
) {
    public CancelSignupRequest {
        token = Text.normalize(token);
    }
}
