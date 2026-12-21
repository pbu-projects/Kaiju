package lol.pbu.kaiju.signup;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

public interface SignupService {

    @NonNull
    List<ShiftRosterEntryView> getShiftRoster(
            @NonNull UUID shiftId,
            @Nullable SignupStatus status,
            @NonNull UUID actorUserId
    );

    @NonNull
    ShiftRosterEntryView removeShiftSignup(
            @NonNull UUID shiftId,
            @NonNull UUID signupId,
            @NonNull UUID actorUserId
    );

    @NonNull
    BookingResult createSignup(
            @NonNull UUID shiftId,
            @NonNull CreateShiftSignupRequest request,
            @Nullable UUID actorUserId,
            @Nullable String idempotencyKey
    );

    @NonNull
    ManagedSignupView getManagedSignup(@Nullable String token);

    @NonNull
    ManagedSignupView cancelManagedSignup(@Nullable String token);

    @NonNull
    ShiftSignup cancelUserSignup(@NonNull UUID signupId, @NonNull UUID actorUserId);

    @NonNull
    ClaimSignupsResult claimGuestSignups(@NonNull UUID actorUserId);

    @NonNull
    ResendManagementLinkResponse resendManagementLink(@NonNull UUID shiftId, @NonNull ResendManagementLinkRequest request);
}
