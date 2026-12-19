package lol.pbu.kaiju.signup;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.shared.Text;

/**
 * Request body for looking up a guest signup using its private management token.
 */
@Serdeable
public record ManageSignupRequest(
        @Nullable
        String token
) {
    public ManageSignupRequest {
        token = Text.normalize(token);
    }
}
