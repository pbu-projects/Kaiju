package lol.pbu.kaiju.plan;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.project.ProjectStatus;
import lol.pbu.kaiju.shift.Shift;
import lol.pbu.kaiju.shift.ShiftSlot;
import lol.pbu.kaiju.signup.ShiftSignup;
import lol.pbu.kaiju.signup.SignupStatus;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * Shift signup summary shown in a signed-in user's personal volunteer plan.
 */
@Serdeable
public record PersonalPlanView(
        UUID id,
        SignupStatus status,
        int groupSize,
        OffsetDateTime createdAt,
        @Nullable OffsetDateTime cancelledAt,
        UUID projectId,
        String projectTitle,
        @Nullable String projectSlug,
        @Nullable String projectImageUrl,
        ProjectStatus projectStatus,
        UUID organizationId,
        String organizationName,
        UUID shiftId,
        OffsetDateTime shiftStartTime,
        OffsetDateTime shiftEndTime,
        boolean isVirtual,
        @Nullable UUID slotId,
        @Nullable String slotTitle,
        @Nullable OffsetDateTime slotStartTime,
        @Nullable OffsetDateTime slotEndTime,
        @Nullable UUID locationId,
        @Nullable String venueName,
        @Nullable String venueAddressLine,
        @Nullable String venueCity,
        @Nullable String venueStateProvince,
        @Nullable String venuePostalCode,
        @Nullable String venueCountryCode,
        @Nullable String venueTimezone,
        @Nullable String timezone,
        @Nullable String accessibilityNotes,
        @Nullable String preparationNotes
) {
    public static PersonalPlanView from(ShiftSignup signup) {
        Shift shift = signup.shift();
        Project project = mapField(shift, Shift::project);
        Organization organization = mapField(project, Project::organization);
        ShiftSlot slot = signup.slot();
        Location location = mapField(shift, Shift::location);
        int resolvedGroupSize = Objects.requireNonNullElse(signup.groupSize(), 1);

        return new PersonalPlanView(
                signup.id(),
                signup.status(),
                resolvedGroupSize,
                signup.createdAt(),
                signup.cancelledAt(),
                mapField(project, Project::id),
                mapField(project, Project::title),
                mapField(project, Project::slug),
                mapField(project, Project::imageUrl),
                mapField(project, Project::status),
                mapField(organization, Organization::id),
                mapField(organization, Organization::name),
                mapField(shift, Shift::id),
                mapField(shift, Shift::startTime),
                mapField(shift, Shift::endTime),
                Boolean.TRUE.equals(mapField(shift, Shift::isVirtual)),
                mapField(slot, ShiftSlot::id),
                mapField(slot, ShiftSlot::title),
                mapField(slot, ShiftSlot::startTime),
                mapField(slot, ShiftSlot::endTime),
                mapField(location, Location::id),
                mapField(location, Location::name),
                mapField(location, Location::addressLine),
                mapField(location, Location::city),
                mapField(location, Location::stateProvince),
                mapField(location, Location::postalCode),
                mapField(location, Location::countryCode),
                mapField(location, Location::timezone),
                mapField(shift, Shift::effectiveTimezone),
                mapField(location, Location::accessibilityNotes),
                mapField(project, Project::preparationNotes)
        );
    }

    private static <T, R> @Nullable R mapField(@Nullable T source, Function<T, R> extractor) {
        return source != null ? extractor.apply(source) : null;
    }
}
