package lol.pbu.kaiju.plan;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import jakarta.validation.Valid;

import java.security.Principal;
import java.util.UUID;

/**
 * Endpoints for signed-in users to view and cancel their personal volunteer shift signups.
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(SecurityRule.IS_AUTHENTICATED)
@Controller("/users/me/plans")
public class PersonalPlanController {

    private final PersonalPlanService personalPlanService;

    public PersonalPlanController(PersonalPlanService personalPlanService) {
        this.personalPlanService = personalPlanService;
    }

    /**
     * Lists the signed-in user's volunteer shift signups.
     * Scope {@code PAST} includes ended shifts or slots as well as non-{@code REGISTERED} signups.
     *
     * @param scope     filter scope ({@code UPCOMING}, {@code PAST}, or {@code ALL}), defaulting to {@code UPCOMING}
     * @param pageable  pagination settings
     * @param principal the authenticated caller
     * @return a page of personal plan items
     */
    @Get
    public Page<PersonalPlanView> getPersonalPlans(
            @Nullable @QueryValue PlanScope scope,
            @Nullable @Valid Pageable pageable,
            Principal principal
    ) {
        UUID userId = UUID.fromString(principal.getName());
        return personalPlanService.listPlans(userId, scope, pageable);
    }

    /**
     * Cancels one of the signed-in user's volunteer shift signups.
     *
     * @param signupId  the signup ID to cancel
     * @param principal the authenticated caller
     * @return the updated personal plan item
     */
    @Post("/{signupId}/cancel")
    public PersonalPlanView cancelPersonalPlan(@PathVariable UUID signupId, Principal principal) {
        UUID userId = UUID.fromString(principal.getName());
        return personalPlanService.cancelPlan(userId, signupId);
    }
}
