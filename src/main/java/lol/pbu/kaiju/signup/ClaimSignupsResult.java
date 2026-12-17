package lol.pbu.kaiju.signup;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.serde.annotation.Serdeable;

import java.util.List;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Serdeable
public record ClaimSignupsResult(
        int claimedCount,
        int skippedConflicts,
        @JsonInclude(ALWAYS)
        List<ShiftSignupView> claimedSignups
) {
    public ClaimSignupsResult {
        claimedSignups = claimedSignups != null ? claimedSignups : List.of();
    }
}
