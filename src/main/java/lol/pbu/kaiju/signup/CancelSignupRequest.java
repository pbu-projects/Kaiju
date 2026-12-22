package lol.pbu.kaiju.signup;

import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.shared.Text;
import org.jspecify.annotations.Nullable;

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
