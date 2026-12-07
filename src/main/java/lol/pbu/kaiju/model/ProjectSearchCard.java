package lol.pbu.kaiju.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

import java.time.OffsetDateTime;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

@Serdeable
public record ProjectSearchCard(
        UUID projectId,
        String projectTitle,
        UUID locationId,
        String locationName,
        OffsetDateTime nextShiftStart,
        double distanceMeters,
        @Nullable
        @JsonInclude(NON_NULL)
        Double latitude,
        @Nullable
        @JsonInclude(NON_NULL)
        Double longitude
) {
    public ProjectSearchCard withoutCoordinates() {
        return new ProjectSearchCard(
                projectId,
                projectTitle,
                locationId,
                locationName,
                nextShiftStart,
                distanceMeters,
                null,
                null
        );
    }
}
