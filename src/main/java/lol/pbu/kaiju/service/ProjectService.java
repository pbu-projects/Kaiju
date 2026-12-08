package lol.pbu.kaiju.service;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.model.ContributionType;
import lol.pbu.kaiju.model.PhysicalDemand;
import lol.pbu.kaiju.model.ProjectDetailView;
import lol.pbu.kaiju.model.ProjectLocationsView;
import lol.pbu.kaiju.model.ProjectSearchCard;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;

import java.util.Optional;
import java.util.UUID;

public interface ProjectService {

    @NonNull
    CursoredPage<Project> getProjects(@Nullable String title, @NonNull CursoredPageable pageable);

    @NonNull
    CursoredPage<Project> getPublicProjects(@NonNull CursoredPageable pageable);

    @NonNull
    CursoredPage<Project> getPublicProjects(@Nullable String title, @NonNull CursoredPageable pageable);

    @NonNull
    Optional<Project> getProjectById(@NonNull UUID id);

    @NonNull
    Optional<ProjectLocationsView> getProjectLocations(
            @NonNull UUID id,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    );

    @NonNull
    Optional<ProjectDetailView> getProjectDetail(
            @NonNull UUID id,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    );

    @NonNull
    Optional<ProjectDetailView> getProjectDetailBySlug(
            @NonNull String slug,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    );

    @NonNull
    Page<ProjectSearchCard> searchByLocation(
            @NonNull Point point,
            double radiusMeters,
            @Nullable ContributionType contributionType,
            @Nullable Integer minAge,
            @Nullable Integer maxGroupSize,
            @Nullable PhysicalDemand physicalDemand,
            boolean includeCoordinates,
            @NonNull Pageable pageable
    );

    @NonNull
    Page<ProjectSearchCard> searchRemote(
            @Nullable ContributionType contributionType,
            @Nullable Integer minAge,
            @Nullable Integer maxGroupSize,
            @Nullable PhysicalDemand physicalDemand,
            @NonNull Pageable pageable
    );

    @NonNull
    Project createProject(@NonNull Project project, @NonNull UUID actorUserId);

    @NonNull
    Project updateProject(@NonNull UUID id, @NonNull Project project, @NonNull UUID actorUserId);

    void deleteProject(@NonNull UUID id, @NonNull UUID actorUserId);

    @NonNull
    Project approveProject(@NonNull UUID id, @NonNull UUID actorUserId);

    @NonNull
    Project rejectProject(@NonNull UUID id, @NonNull UUID actorUserId);
}
