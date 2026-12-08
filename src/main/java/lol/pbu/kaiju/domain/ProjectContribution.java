package lol.pbu.kaiju.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.Relation;
import io.micronaut.serde.annotation.Serdeable;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.model.AvailabilityUnit;
import lol.pbu.kaiju.model.ContributionType;

import java.util.UUID;

import static io.micronaut.data.annotation.Relation.Kind.MANY_TO_ONE;

@Serdeable
@MappedEntity("project_contributions")
public record ProjectContribution(
        @Id
        @GeneratedValue
        UUID id,

        @Relation(MANY_TO_ONE)
        @Nullable
        @JsonIgnore
        @Schema(hidden = true)
        Project project,

        @NotNull(message = "Contribution type is required.")
        ContributionType contributionType,

        @NotNull(message = "Availability unit is required.")
        AvailabilityUnit availabilityUnit,

        @Nullable
        @Size(max = 150, message = "Contribution title must be at most 150 characters.")
        String title,

        @Nullable
        @Size(max = 2000, message = "Contribution description must be at most 2000 characters.")
        String description
) {
    public ProjectContribution {
        availabilityUnit = availabilityUnit != null ? availabilityUnit : AvailabilityUnit.SPOT;
        title = Location.normalizeText(title);
        description = Location.normalizeText(description);
    }

    public static ProjectContribution forCreation(
            @NotNull ContributionType contributionType,
            @Nullable AvailabilityUnit availabilityUnit,
            @Nullable String title,
            @Nullable String description
    ) {
        return new ProjectContribution(null, null, contributionType, availabilityUnit, title, description);
    }

    public ProjectContribution withId(@NotNull UUID newId) {
        return new ProjectContribution(
                newId,
                this.project(),
                this.contributionType(),
                this.availabilityUnit(),
                this.title(),
                this.description()
        );
    }

    public ProjectContribution withProject(@Nullable Project newProject) {
        return new ProjectContribution(
                this.id(),
                newProject,
                this.contributionType(),
                this.availabilityUnit(),
                this.title(),
                this.description()
        );
    }
}
