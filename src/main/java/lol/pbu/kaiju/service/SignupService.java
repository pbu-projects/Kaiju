package lol.pbu.kaiju.service;

import lol.pbu.kaiju.domain.ShiftSignup;
import lol.pbu.kaiju.dto.CreateShiftSignupRequest;
import lol.pbu.kaiju.model.BookingResult;
import lol.pbu.kaiju.model.ClaimSignupsResult;
import lol.pbu.kaiju.model.ManagedSignupView;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

public interface SignupService {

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
}
