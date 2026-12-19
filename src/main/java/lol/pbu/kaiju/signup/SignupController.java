package lol.pbu.kaiju.signup;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import lol.pbu.kaiju.shared.Text;

import java.util.Arrays;
import java.util.Objects;

import static io.micronaut.security.rules.SecurityRule.IS_ANONYMOUS;
import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;

/**
 * Public endpoints for guests to look up and cancel shift signups using a private management token.
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/signups")
public class SignupController {

    public static final String MANAGEMENT_TOKEN_HEADER = "X-Signup-Management-Token";

    private final SignupService signupService;

    public SignupController(SignupService signupService) {
        this.signupService = signupService;
    }

    /**
     * Looks up a guest signup and its shift details using its private management token.
     * Accepts the token from the {@code X-Signup-Management-Token} header first, or from the {@code token} query parameter.
     * Throws 400 BAD_REQUEST if the token is missing, blank, or longer than 256 characters.
     * Throws 404 NOT_FOUND if no active project signup matches the token.
     *
     * @param headerToken optional management token from the {@code X-Signup-Management-Token} header
     * @param token       optional management token from the query string
     * @return the signup and shift details
     */
    @Secured(IS_ANONYMOUS)
    @Get("/manage")
    public ManagedSignupView getManagedSignup(
            @Nullable @Header(MANAGEMENT_TOKEN_HEADER) String headerToken,
            @Nullable @QueryValue String token
    ) {
        return signupService.getManagedSignup(resolveManagementToken(headerToken, token));
    }

    /**
     * Looks up a guest signup and its shift details without placing the private token in the URL.
     * Accepts the token from the {@code X-Signup-Management-Token} header first, or from the JSON request body.
     * Throws 400 BAD_REQUEST if the token is missing, blank, or longer than 256 characters.
     * Throws 404 NOT_FOUND if no active project signup matches the token.
     *
     * @param headerToken optional management token from the {@code X-Signup-Management-Token} header
     * @param request     optional request body holding the management token
     * @return the signup and shift details
     */
    @Secured(IS_ANONYMOUS)
    @Post("/manage")
    public ManagedSignupView lookupManagedSignup(
            @Nullable @Header(MANAGEMENT_TOKEN_HEADER) String headerToken,
            @Nullable @Body ManageSignupRequest request
    ) {
        return signupService.getManagedSignup(
                resolveManagementToken(headerToken, request != null ? request.token() : null)
        );
    }

    /**
     * Cancels a guest signup using its private management token.
     * Accepts the token from the {@code X-Signup-Management-Token} header first, then the {@code token} query parameter,
     * and finally the JSON request body.
     * Calling cancel again on an already cancelled signup returns the cancelled signup without error.
     * Throws 400 BAD_REQUEST if the token is missing, blank, longer than 256 characters, or the shift or slot has already ended.
     * Throws 404 NOT_FOUND if no active project signup matches the token.
     * Throws 409 CONFLICT if the signup status cannot be cancelled.
     *
     * @param headerToken optional management token from the {@code X-Signup-Management-Token} header
     * @param token       optional management token from the query string
     * @param request     optional request body holding the management token
     * @return the updated signup details
     */
    @Secured(IS_ANONYMOUS)
    @Post("/manage/cancel")
    public ManagedSignupView cancelManagedSignup(
            @Nullable @Header(MANAGEMENT_TOKEN_HEADER) String headerToken,
            @Nullable @QueryValue String token,
            @Nullable @Body CancelSignupRequest request
    ) {
        String effectiveToken = resolveManagementToken(
                headerToken,
                token,
                request != null ? request.token() : null
        );
        return signupService.cancelManagedSignup(effectiveToken);
    }

    @Nullable
    private static String resolveManagementToken(@Nullable String... candidates) {
        return Arrays.stream(candidates)
                .map(Text::normalize)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }
}
