package lol.pbu.kaiju.service;

import lol.pbu.kaiju.dto.CreateShiftSignupRequest;
import lol.pbu.kaiju.model.BookingResult;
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
}
