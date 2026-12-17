package lol.pbu.kaiju.project;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lol.pbu.kaiju.organization.OrganizationSummary;

import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Serdeable
public record ProjectDetailView(
        UUID id,
        String title,
        String description,
        ProjectType projectType,
        ProjectStatus status,
        @Nullable String slug,
        @Nullable String imageUrl,
        String canonicalPath,
        OrganizationSummary organization,
        @Nullable Integer minAge,
        @Nullable Integer maxGroupSize,
        @Nullable PhysicalDemand physicalDemand,
        @Nullable String preparationNotes,
        @JsonInclude(ALWAYS)
        List<ProjectContributionView> contributions,
        @JsonInclude(ALWAYS)
        List<LocationScheduleView> locations,
        @JsonInclude(ALWAYS)
        List<LocationShiftView> virtualShifts,
        OffsetDateTime createdAt
) {
    public ProjectDetailView {
        contributions = contributions != null ? contributions : List.of();
        locations = locations != null ? locations : List.of();
        virtualShifts = virtualShifts != null ? virtualShifts : List.of();
    }

    public static String canonicalPathFor(UUID id, @Nullable String slug) {
        return slug != null && !slug.isBlank() ? "/projects/" + id + "/" + slug.trim() : "/projects/" + id;
    }

    public static ProjectDetailView from(Project project, ProjectLocationsView locationsView) {
        List<ProjectContributionView> contributionViews = project.contributions() != null
                ? project.contributions().stream()
                        .filter(Objects::nonNull)
                        .map(ProjectContributionView::from)
                        .sorted(Comparator.comparing(
                                ProjectContributionView::id,
                                Comparator.nullsLast(Comparator.naturalOrder())
                        ))
                        .toList()
                : List.of();
        return new ProjectDetailView(
                project.id(),
                project.title(),
                project.description(),
                project.projectType(),
                project.status(),
                project.slug(),
                project.imageUrl(),
                canonicalPathFor(project.id(), project.slug()),
                OrganizationSummary.from(project.organization()),
                project.minAge(),
                project.maxGroupSize(),
                project.physicalDemand(),
                project.preparationNotes(),
                contributionViews,
                locationsView.locations(),
                locationsView.virtualShifts(),
                project.createdAt()
        );
    }
}
