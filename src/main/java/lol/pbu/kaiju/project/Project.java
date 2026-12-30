package lol.pbu.kaiju.project;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Creator;
import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.MappedProperty;
import io.micronaut.data.annotation.Relation;
import io.micronaut.data.annotation.sql.JoinTable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.boundary.Boundary;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.moderation.ModerationTier;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.region.AdministrativeRegion;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;
import static io.micronaut.data.annotation.Relation.Kind.MANY_TO_MANY;
import static io.micronaut.data.annotation.Relation.Kind.MANY_TO_ONE;
import static io.micronaut.data.annotation.Relation.Kind.ONE_TO_MANY;

@Serdeable
@MappedEntity("projects")
public record Project(
        @Id
        @GeneratedValue
        UUID id,

        @Relation(MANY_TO_ONE)
        @NotNull(message = "Project organization is required.")
        Organization organization,

        @Relation(MANY_TO_ONE)
        @MappedProperty("managing_region_id")
        @Nullable AdministrativeRegion managingRegion,

        @NotBlank(message = "Project title is required.")
        @Size(min = 1, max = 255, message = "Project title must be between 1 and 255 characters.")
        String title,

        @NotBlank(message = "Project description is required.")
        String description,

        @NotNull(message = "Project type is required.")
        ProjectType projectType,

        @NotNull(message = "Project status is required.")
        ProjectStatus status,

        OffsetDateTime createdAt,
        @Nullable OffsetDateTime deletedAt,

        @Relation(MANY_TO_ONE)
        @MappedProperty("deleted_by")
        @Nullable User deletedBy,

        @Relation(MANY_TO_MANY)
        @JoinTable(name = "project_locations")
        @Nullable
        @JsonInclude(NON_NULL)
        List<Location> locations, //can be empty if the project is a virtual one

        @Relation(MANY_TO_MANY)
        @JoinTable(name = "project_boundaries")
        @Nullable
        @JsonInclude(NON_NULL)
        List<Boundary> boundaries,

        @Nullable
        @Size(max = 500, message = "Project image URL must be at most 500 characters.")
        @Pattern(regexp = "(?i)^https://.+", message = "Project image URL must start with https://.")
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

        @Relation(value = ONE_TO_MANY, mappedBy = "project")
        @Nullable
        @JsonInclude(NON_NULL)
        List<ProjectContribution> contributions,

        @Nullable
        @JsonInclude(NON_NULL)
        @Size(max = 1000, message = "Rejection reason must be at most 1000 characters.")
        String rejectionReason,

        @Nullable
        @JsonInclude(NON_NULL)
        ModerationTier moderationTier,

        @Nullable
        @JsonInclude(NON_NULL)
        OffsetDateTime escalationDeadlineAt,

        @Nullable
        @JsonInclude(NON_NULL)
        OffsetDateTime escalatedAt
) {
    @Creator
    public Project {
    }

    public Project(
            UUID id,
            Organization organization,
            @Nullable AdministrativeRegion managingRegion,
            String title,
            String description,
            ProjectType projectType,
            ProjectStatus status,
            OffsetDateTime createdAt,
            @Nullable OffsetDateTime deletedAt,
            @Nullable User deletedBy,
            @Nullable List<Location> locations,
            @Nullable List<Boundary> boundaries
    ) {
        this(
                id,
                organization,
                managingRegion,
                title,
                description,
                projectType,
                status,
                createdAt,
                deletedAt,
                deletedBy,
                locations,
                boundaries,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }

    @SuppressWarnings("java:S107")
    public Project(
            UUID id,
            Organization organization,
            @Nullable AdministrativeRegion managingRegion,
            String title,
            String description,
            ProjectType projectType,
            ProjectStatus status,
            OffsetDateTime createdAt,
            @Nullable OffsetDateTime deletedAt,
            @Nullable User deletedBy,
            @Nullable List<Location> locations,
            @Nullable List<Boundary> boundaries,
            @Nullable String imageUrl,
            @Nullable String slug,
            @Nullable Integer minAge,
            @Nullable Integer maxGroupSize,
            @Nullable PhysicalDemand physicalDemand,
            @Nullable String preparationNotes,
            @Nullable List<ProjectContribution> contributions
    ) {
        this(
                id,
                organization,
                managingRegion,
                title,
                description,
                projectType,
                status,
                createdAt,
                deletedAt,
                deletedBy,
                locations,
                boundaries,
                imageUrl,
                slug,
                minAge,
                maxGroupSize,
                physicalDemand,
                preparationNotes,
                contributions,
                null,
                null,
                null,
                null
        );
    }

    public static Project forId(@NotNull UUID id) {
        return new Project(id, null, null, null, null, null, null, null, null, null, null, null);
    }

    public static Project forCreation(
            @Nullable Organization organization,
            @Nullable AdministrativeRegion managingRegion,
            @NotNull String title,
            @NotNull String description,
            @NotNull ProjectType projectType,
            @Nullable ProjectStatus status,
            @Nullable List<Location> locations,
            @Nullable List<Boundary> boundaries
    ) {
        return forCreation(
                organization,
                managingRegion,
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

    @SuppressWarnings("java:S107")
    public static Project forCreation(
            @Nullable Organization organization,
            @Nullable AdministrativeRegion managingRegion,
            @NotNull String title,
            @NotNull String description,
            @NotNull ProjectType projectType,
            @Nullable ProjectStatus status,
            @Nullable List<Location> locations,
            @Nullable List<Boundary> boundaries,
            @Nullable String imageUrl,
            @Nullable String slug,
            @Nullable Integer minAge,
            @Nullable Integer maxGroupSize,
            @Nullable PhysicalDemand physicalDemand,
            @Nullable String preparationNotes,
            @Nullable List<ProjectContribution> contributions
    ) {
        return new Project(
                null,
                organization,
                managingRegion,
                title,
                description,
                projectType,
                status,
                null,
                null,
                null,
                locations,
                boundaries,
                Text.normalize(imageUrl),
                Text.normalize(slug),
                minAge,
                maxGroupSize,
                physicalDemand,
                Text.normalize(preparationNotes),
                contributions,
                null,
                null,
                null,
                null
        );
    }

    public static Project forUpdate(
            @NotNull UUID id,
            @Nullable Organization organization,
            @Nullable AdministrativeRegion managingRegion,
            @NotNull String title,
            @NotNull String description,
            @NotNull ProjectType projectType,
            @Nullable List<Location> locations,
            @Nullable List<Boundary> boundaries
    ) {
        return forUpdate(
                id,
                organization,
                managingRegion,
                title,
                description,
                projectType,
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

    @SuppressWarnings("java:S107")
    public static Project forUpdate(
            @NotNull UUID id,
            @Nullable Organization organization,
            @Nullable AdministrativeRegion managingRegion,
            @NotNull String title,
            @NotNull String description,
            @NotNull ProjectType projectType,
            @Nullable List<Location> locations,
            @Nullable List<Boundary> boundaries,
            @Nullable String imageUrl,
            @Nullable String slug,
            @Nullable Integer minAge,
            @Nullable Integer maxGroupSize,
            @Nullable PhysicalDemand physicalDemand,
            @Nullable String preparationNotes,
            @Nullable List<ProjectContribution> contributions
    ) {
        return new Project(
                id,
                organization,
                managingRegion,
                title,
                description,
                projectType,
                null,
                null,
                null,
                null,
                locations,
                boundaries,
                Text.normalize(imageUrl),
                Text.normalize(slug),
                minAge,
                maxGroupSize,
                physicalDemand,
                Text.normalize(preparationNotes),
                contributions,
                null,
                null,
                null,
                null
        );
    }

    /**
     * Instead of using setters, this method gives the opportunity to take an existing project ID and assign that to
     * the project properties in this project record.
     * @param newId The UUID to assign to the project.
     * @return A new {@link Project} with the given ID.
     */
    public Project withId(@NotNull UUID newId) {
        return new Project(
                newId,
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withOrganization(@Nullable Organization newOrganization) {
        return new Project(
                this.id(),
                newOrganization,
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withoutOrganizationLocations() {
        return this.organization() != null && this.organization().locations() != null
                ? withOrganization(this.organization().withLocations(null))
                : this;
    }

    public Project withStatus(@NotNull ProjectStatus newStatus) {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                newStatus,
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withLocations(@NotNull List<Location> newLocations) {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                newLocations,
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withBoundaries(@NotNull List<Boundary> newBoundaries) {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                newBoundaries,
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withSlug(@Nullable String newSlug) {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                Text.normalize(newSlug),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withImageUrl(@Nullable String newImageUrl) {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                Text.normalize(newImageUrl),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withContributions(@Nullable List<ProjectContribution> newContributions) {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                newContributions,
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withCreationDetails(
            @NotNull Organization newOrganization,
            @Nullable AdministrativeRegion newManagingRegion,
            @NotNull ProjectStatus newStatus,
            @NotNull OffsetDateTime newCreatedAt,
            @NotNull List<Location> newLocations,
            @NotNull List<Boundary> newBoundaries
    ) {
        return withCreationDetails(
                newOrganization,
                newManagingRegion,
                newStatus,
                newCreatedAt,
                newLocations,
                newBoundaries,
                this.slug(),
                this.contributions()
        );
    }

    @SuppressWarnings("java:S107")
    public Project withCreationDetails(
            @NotNull Organization newOrganization,
            @Nullable AdministrativeRegion newManagingRegion,
            @NotNull ProjectStatus newStatus,
            @NotNull OffsetDateTime newCreatedAt,
            @NotNull List<Location> newLocations,
            @NotNull List<Boundary> newBoundaries,
            @Nullable String newSlug,
            @Nullable List<ProjectContribution> newContributions
    ) {
        return new Project(
                null,
                newOrganization,
                newManagingRegion,
                this.title(),
                this.description(),
                this.projectType(),
                newStatus,
                newCreatedAt,
                null,
                null,
                newLocations,
                newBoundaries,
                Text.normalize(this.imageUrl()),
                Text.normalize(newSlug),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                Text.normalize(this.preparationNotes()),
                newContributions,
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withUpdatedDetails(
            @Nullable Organization newOrganization,
            @Nullable AdministrativeRegion newManagingRegion,
            @NotNull Project source,
            @NotNull ProjectStatus newStatus,
            @NotNull List<Location> newLocations,
            @NotNull List<Boundary> newBoundaries
    ) {
        return withUpdatedDetails(
                newOrganization,
                newManagingRegion,
                source,
                newStatus,
                newLocations,
                newBoundaries,
                this.slug(),
                this.contributions()
        );
    }

    @SuppressWarnings("java:S107")
    public Project withUpdatedDetails(
            @Nullable Organization newOrganization,
            @Nullable AdministrativeRegion newManagingRegion,
            @NotNull Project source,
            @NotNull ProjectStatus newStatus,
            @NotNull List<Location> newLocations,
            @NotNull List<Boundary> newBoundaries,
            @Nullable String newSlug,
            @Nullable List<ProjectContribution> newContributions
    ) {
        return new Project(
                this.id(),
                newOrganization,
                newManagingRegion,
                source.title(),
                source.description(),
                source.projectType(),
                newStatus,
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                newLocations,
                newBoundaries,
                Text.normalize(source.imageUrl()),
                Text.normalize(newSlug),
                source.minAge(),
                source.maxGroupSize(),
                source.physicalDemand(),
                Text.normalize(source.preparationNotes()),
                newContributions,
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withDeleted(@NotNull OffsetDateTime newDeletedAt, @NotNull User newDeletedBy) {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                newDeletedAt,
                newDeletedBy,
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                this.rejectionReason(),
                this.moderationTier(),
                this.escalationDeadlineAt(),
                this.escalatedAt()
        );
    }

    public Project withModerationState(
            @Nullable AdministrativeRegion newManagingRegion,
            @Nullable String newRejectionReason,
            @Nullable ModerationTier newModerationTier,
            @Nullable OffsetDateTime newEscalationDeadlineAt,
            @Nullable OffsetDateTime newEscalatedAt
    ) {
        return new Project(
                this.id(),
                this.organization(),
                newManagingRegion,
                this.title(),
                this.description(),
                this.projectType(),
                this.status(),
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                newRejectionReason,
                newModerationTier,
                newEscalationDeadlineAt,
                newEscalatedAt
        );
    }

    public Project withApproved() {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                ProjectStatus.ACTIVE,
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                null,
                null,
                null,
                null
        );
    }

    public Project withRejected(@NonNull String reason) {
        return new Project(
                this.id(),
                this.organization(),
                this.managingRegion(),
                this.title(),
                this.description(),
                this.projectType(),
                ProjectStatus.REJECTED,
                this.createdAt(),
                this.deletedAt(),
                this.deletedBy(),
                this.locations(),
                this.boundaries(),
                this.imageUrl(),
                this.slug(),
                this.minAge(),
                this.maxGroupSize(),
                this.physicalDemand(),
                this.preparationNotes(),
                this.contributions(),
                reason,
                null,
                null,
                null
        );
    }
}
