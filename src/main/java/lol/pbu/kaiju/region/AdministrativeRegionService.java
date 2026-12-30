package lol.pbu.kaiju.region;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AdministrativeRegionService {

    @NonNull
    CursoredPage<AdministrativeRegion> getAdministrativeRegions(@NonNull CursoredPageable pageable);

    @NonNull
    Optional<AdministrativeRegion> getAdministrativeRegionById(@NonNull UUID id);

    @NonNull
    AdministrativeRegion createAdministrativeRegion(@NonNull CreateAdministrativeRegionRequest request, @NonNull UUID actorUserId);

    @NonNull
    AdministrativeRegion updateAdministrativeRegion(@NonNull UUID id, @NonNull UpdateAdministrativeRegionRequest request, @NonNull UUID actorUserId);

    void deleteAdministrativeRegion(@NonNull UUID id, @NonNull UUID actorUserId);

    @NonNull
    IngestBoundaryResponse applyIngestedBoundary(
            @NonNull UUID regionId,
            @NonNull String geomJson,
            double tolerance,
            @NonNull String sourceUrl,
            @NonNull UUID actorUserId
    );

    @NonNull
    Optional<RegionCoordinateResolution> resolveCoordinates(double lat, double lon);

    @NonNull
    Page<RegionSummary> searchRegionSummaries(
            @Nullable String country,
            @Nullable Integer level,
            @Nullable UUID parentRegionId,
            @Nullable String query,
            @Nullable Pageable pageable
    );

    @NonNull
    Page<RegionSummary> getChildRegions(
            @NonNull UUID parentRegionId,
            @Nullable Integer level,
            @Nullable Pageable pageable
    );

    @NonNull
    Page<RegionSummary> getStates(@Nullable Pageable pageable);

    @NonNull
    Optional<RegionSummary> findState(@Nullable String state);

    @NonNull
    Page<RegionSummary> getCounties(@Nullable String state, @Nullable Pageable pageable);

    @NonNull
    Page<RegionSummary> getCities(@Nullable String state, @Nullable String county, @Nullable Pageable pageable);

    @NonNull
    List<CoveringRegion> findCoveringRegions(double lat, double lon);

    @NonNull
    Optional<CoveringRegion> findMostSpecificRegion(double lat, double lon);

    @NonNull
    List<RegionSpecialist> findSpecialistsForRegion(@NonNull UUID regionId);

    @NonNull
    List<RegionSpecialist> findNearestSpecialists(double lat, double lon, int limit);

    @NonNull
    CursoredPage<RegionUser> getRegionUsers(@NonNull CursoredPageable pageable);

    @NonNull
    Optional<RegionUser> getRegionUser(@NonNull UUID userId, @NonNull UUID regionId, @NonNull UUID actorUserId);

    @NonNull
    List<RegionUser> getRegionMembers(@NonNull UUID regionId, @NonNull UUID actorUserId);

    @NonNull
    RegionUser addRegionUser(@NonNull CreateRegionUserRequest request, @NonNull UUID actorUserId);

    @NonNull
    RegionUser updateRegionUser(
            @NonNull UUID userId,
            @NonNull UUID regionId,
            @NonNull UpdateRegionUserRequest request,
            @NonNull UUID actorUserId
    );

    void deleteRegionUser(@NonNull UUID userId, @NonNull UUID regionId, @NonNull UUID actorUserId);
}
