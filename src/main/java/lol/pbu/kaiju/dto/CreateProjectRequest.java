package lol.pbu.kaiju.dto;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.model.PhysicalDemand;
import lol.pbu.kaiju.model.ProjectStatus;
import lol.pbu.kaiju.model.ProjectType;

import java.util.List;
import java.util.UUID;

@Serdeable
public record CreateProjectRequest(
        @NotNull(message = "Project organization ID is required.")
        UUID organizationId,

        @Nullable
        UUID managingRegionId,

        @NotBlank(message = "Project title is required.")
        @Size(min = 1, max = 255, message = "Project title must be between 1 and 255 characters.")
        String title,

        @NotBlank(message = "Project description is required.")
        @Size(min = 20, max = 4000, message = "Project description must be between 20 and 4000 characters.")
        String description,

        @NotNull(message = "Project type is required.")
        ProjectType projectType,

        @Nullable
        ProjectStatus status,

        @Nullable
        @Size(max = 50, message = "Project cannot have more than 50 locations.")
        @Valid
        List<ProjectLocationRequest> locations,

        @NotNull(message = "Project boundaries are required.")
        @NotEmpty(message = "Project boundaries must not be empty.")
        @Size(max = 50, message = "Project cannot have more than 50 boundaries.")
        @Valid
        List<ProjectBoundaryRequest> boundaries,

        @Nullable
        @Size(max = 500, message = "Project image URL must be at most 500 characters.")
        @Pattern(regexp = "(?i)^https?://.+", message = "Project image URL must start with http:// or https://.")
        String imageUrl,

        @Nullable
        @Size(max = 200, message = "Project slug must be at most 200 characters.")
        String slug,

        @Nullable
        @Min(value = 0, message = "Minimum age must be at least 0.")
        Integer minAge,

        @Nullable
        @Min(value = 1, message = "Maximum group size must be at least 1.")
        Integer maxGroupSize,

        @Nullable
        PhysicalDemand physicalDemand,

        @Nullable
        @Size(max = 4000, message = "Project preparation notes must be at most 4000 characters.")
        String preparationNotes,

        @Nullable
        @Size(max = 50, message = "Project cannot have more than 50 contributions.")
        @Valid
        List<ProjectContributionRequest> contributions
) {
    public CreateProjectRequest {
        imageUrl = Location.normalizeText(imageUrl);
        slug = Location.normalizeText(slug);
        preparationNotes = Location.normalizeText(preparationNotes);
    }

    public CreateProjectRequest(
            UUID organizationId,
            @Nullable UUID managingRegionId,
            String title,
            String description,
            ProjectType projectType,
            @Nullable ProjectStatus status,
            @Nullable List<ProjectLocationRequest> locations,
            List<ProjectBoundaryRequest> boundaries
    ) {
        this(
                organizationId,
                managingRegionId,
                title,
                description,
                projectType,
                status,
                locations,
                boundaries,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }
}
