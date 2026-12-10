package lol.pbu.kaiju.controller;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.dto.CancelSignupRequest;
import lol.pbu.kaiju.model.ManagedSignupView;
import lol.pbu.kaiju.service.SignupService;

import static io.micronaut.security.rules.SecurityRule.IS_ANONYMOUS;
import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;

/**
 * Public endpoints for guests to look up and cancel shift signups using a private management token.
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/signups")
public class SignupController {

    private final SignupService signupService;

    public SignupController(SignupService signupService) {
        this.signupService = signupService;
    }

    /**
     * Looks up a guest signup and its shift details using its private management token.
     * Throws 400 BAD_REQUEST if the token is missing or blank.
     * Throws 404 NOT_FOUND if no active project signup matches the token.
     *
     * @param token the private management token
     * @return the signup and shift details
     */
    @Secured(IS_ANONYMOUS)
    @Get("/manage")
    public ManagedSignupView getManagedSignup(@Nullable @QueryValue String token) {
        return signupService.getManagedSignup(token);
    }

    /**
     * Cancels a guest signup using its private management token.
     * Accepts the token as a query parameter or in the request body.
     * Calling cancel again on an already cancelled signup returns the cancelled signup without error.
     * Throws 400 BAD_REQUEST if the token is missing or the shift or slot has already ended.
     * Throws 404 NOT_FOUND if no active project signup matches the token.
     * Throws 409 CONFLICT if the signup status cannot be cancelled.
     *
     * @param token   optional management token from the query string
     * @param request optional request body holding the management token
     * @return the updated signup details
     */
    @Secured(IS_ANONYMOUS)
    @Post("/manage/cancel")
    public ManagedSignupView cancelManagedSignup(
            @Nullable @QueryValue String token,
            @Nullable @Body CancelSignupRequest request
    ) {
        String normalizedQueryToken = Location.normalizeText(token);
        String bodyToken = request != null ? request.token() : null;
        String effectiveToken = normalizedQueryToken != null ? normalizedQueryToken : bodyToken;
        return signupService.cancelManagedSignup(effectiveToken);
    }
}
