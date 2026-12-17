package lol.pbu.kaiju.plan;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.signup.ShiftSignup;
import lol.pbu.kaiju.signup.SignupService;
import org.jspecify.annotations.NonNull;

import java.util.UUID;

@Singleton
public class PersonalPlanService {

    private final PersonalPlanRepository personalPlanRepository;
    private final AuthorizationService authorizationService;
    private final SignupService signupService;

    public PersonalPlanService(
            PersonalPlanRepository personalPlanRepository,
            AuthorizationService authorizationService,
            SignupService signupService
    ) {
        this.personalPlanRepository = personalPlanRepository;
        this.authorizationService = authorizationService;
        this.signupService = signupService;
    }

    @Transactional(readOnly = true)
    @NonNull
    public Page<PersonalPlanView> listPlans(
            @NonNull UUID actorUserId,
            @Nullable PlanScope scope,
            @Nullable Pageable pageable
    ) {
        authorizationService.requireActor(actorUserId);
        Pageable normalized = PageRequests.normalizePageable(pageable);
        PlanScope resolvedScope = scope != null ? scope : PlanScope.UPCOMING;
        return switch (resolvedScope) {
            case UPCOMING -> personalPlanRepository.findUpcomingPlans(actorUserId, normalized);
            case PAST -> personalPlanRepository.findPastPlans(actorUserId, normalized);
            case ALL -> personalPlanRepository.findAllPlans(actorUserId, normalized);
        };
    }

    @NonNull
    public PersonalPlanView cancelPlan(@NonNull UUID actorUserId, @NonNull UUID signupId) {
        ShiftSignup cancelled = signupService.cancelUserSignup(signupId, actorUserId);
        return PersonalPlanView.from(cancelled);
    }
}
