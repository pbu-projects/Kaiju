package lol.pbu.kaiju.project;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.organization.OrganizationSummary;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.shift.Shift;
import lol.pbu.kaiju.shift.ShiftService;
import lol.pbu.kaiju.shift.ShiftView;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Singleton
public class ProjectReadService {

    private static final LocalDate MIN_SEARCH_DATE = LocalDate.of(1900, 1, 1);
    private static final LocalDate MAX_SEARCH_DATE = LocalDate.of(2100, 12, 31);

    private final ProjectRepository projectRepository;
    private final ProjectContributionRepository projectContributionRepository;
    private final ShiftService shiftService;
    private final AuthorizationService authorizationService;

    public ProjectReadService(
            ProjectRepository projectRepository,
            ProjectContributionRepository projectContributionRepository,
            ShiftService shiftService,
            AuthorizationService authorizationService
    ) {
        this.projectRepository = projectRepository;
        this.projectContributionRepository = projectContributionRepository;
        this.shiftService = shiftService;
        this.authorizationService = authorizationService;
    }

    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getProjects(@Nullable String title, @NonNull CursoredPageable pageable) {
        boolean hasTitle = title != null && !title.isBlank();
        CursoredPage<Project> page = hasTitle
                ? projectRepository.findByTitleAndDeletedAtIsNull(title, pageable)
                : projectRepository.findByDeletedAtIsNull(pageable);
        return page.map(Project::withoutOrganizationLocations);
    }

    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getPublicProjects(@NonNull CursoredPageable pageable) {
        return getPublicProjects(null, pageable);
    }

    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Project> getPublicProjects(@Nullable String title, @NonNull CursoredPageable pageable) {
        boolean hasTitle = title != null && !title.isBlank();
        CursoredPage<ProjectPageRow> page = hasTitle
                ? projectRepository.findByTitleAndStatus(title, ProjectStatus.ACTIVE, pageable)
                : projectRepository.findByStatus(ProjectStatus.ACTIVE, pageable);
        return PageRequests.hydrateCursoredPage(
                page,
                ProjectPageRow::id,
                projectRepository::findByIdIn,
                Project::id
        ).map(Project::withoutOrganizationLocations);
    }

    @Transactional(readOnly = true)
    @NonNull
    public Optional<Project> getProjectById(@NonNull UUID id) {
        return projectRepository.findByIdAndDeletedAtIsNull(id)
                .map(Project::withoutOrganizationLocations);
    }

    @Transactional(readOnly = true)
    @NonNull
    public Optional<Project> getVisibleProjectById(@NonNull UUID id, @Nullable UUID actorUserId) {
        return findVisibleProject(() -> projectRepository.findByIdAndDeletedAtIsNull(id), actorUserId);
    }

    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectLocationsView> getProjectLocations(
            @NonNull UUID id,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        return findVisibleProject(() -> projectRepository.findByIdAndDeletedAtIsNull(id), actorUserId)
                .map(project -> buildProjectLocationsView(project, upcomingOnly));
    }

    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectDetailView> getProjectDetail(
            @NonNull UUID id,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        return findVisibleProject(() -> projectRepository.findByIdAndDeletedAtIsNull(id), actorUserId)
                .map(project -> toProjectDetailView(project, upcomingOnly));
    }

    @Transactional(readOnly = true)
    @NonNull
    public Optional<ProjectDetailView> getProjectDetailBySlug(
            @NonNull String slug,
            boolean upcomingOnly,
            @Nullable UUID actorUserId
    ) {
        String normalizedSlug = Text.normalize(slug);
        return findVisibleProject(
                () -> normalizedSlug == null
                        ? Optional.empty()
                        : projectRepository.findBySlugIgnoreCaseAndDeletedAtIsNull(normalizedSlug),
                actorUserId
        ).map(project -> toProjectDetailView(project, upcomingOnly));
    }

    @Transactional(readOnly = true)
    @NonNull
    public Page<ProjectSearchCard> searchByLocation(
            @NonNull Point point,
            double radiusMeters,
            @Nullable ProjectSearchFilters filters,
            boolean includeCoordinates,
            @NonNull Pageable pageable
    ) {
        ProjectSearchFilters effectiveFilters = filters != null ? filters : ProjectSearchFilters.empty();
        String keywordPattern = normalizeKeywordPattern(effectiveFilters.keyword());
        validateDateRange(effectiveFilters.startDate(), effectiveFilters.endDate());
        ProjectSearchSort requestedSort = effectiveFilters.sort();
        ProjectSearchSort effectiveSort = requestedSort != null
                ? requestedSort
                : ProjectSearchSort.NEAREST;
        Pageable effectivePageable = PageRequests.normalizePageable(pageable);
        Page<ProjectSearchCardRow> rows = projectRepository.searchByLocation(
                point,
                radiusMeters,
                effectiveFilters.contributionType(),
                effectiveFilters.minAge(),
                effectiveFilters.maxGroupSize(),
                effectiveFilters.physicalDemand(),
                keywordPattern,
                effectiveFilters.startDate(),
                effectiveFilters.endDate(),
                effectiveSort,
                effectivePageable
        );
        return hydrateSearchCards(rows, includeCoordinates);
    }

    @Transactional(readOnly = true)
    @NonNull
    public Page<ProjectSearchCard> searchRemote(
            @Nullable ProjectSearchFilters filters,
            @NonNull Pageable pageable
    ) {
        ProjectSearchFilters effectiveFilters = filters != null ? filters : ProjectSearchFilters.empty();
        String keywordPattern = normalizeKeywordPattern(effectiveFilters.keyword());
        validateDateRange(effectiveFilters.startDate(), effectiveFilters.endDate());
        ProjectSearchSort requestedSort = effectiveFilters.sort();
        ProjectSearchSort effectiveSort = requestedSort != null
                ? requestedSort
                : ProjectSearchSort.SOONEST;
        if (effectiveSort == ProjectSearchSort.NEAREST) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "NEAREST sort is not supported for remote search");
        }
        Pageable effectivePageable = PageRequests.normalizePageable(pageable);
        Page<ProjectSearchCardRow> rows = projectRepository.searchRemote(
                effectiveFilters.contributionType(),
                effectiveFilters.minAge(),
                effectiveFilters.maxGroupSize(),
                effectiveFilters.physicalDemand(),
                keywordPattern,
                effectiveFilters.startDate(),
                effectiveFilters.endDate(),
                effectiveSort,
                effectivePageable
        );
        return hydrateSearchCards(rows, false);
    }

    private @Nullable String normalizeKeywordPattern(@Nullable String rawKeyword) {
        if (rawKeyword != null && rawKeyword.indexOf('\0') >= 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Keyword must not contain null bytes");
        }
        String normalized = Text.normalize(rawKeyword);
        if (normalized == null) {
            return null;
        }
        if (normalized.length() > ProjectSearchFilters.MAX_KEYWORD_LENGTH) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Keyword must be at most " + ProjectSearchFilters.MAX_KEYWORD_LENGTH + " characters"
            );
        }
        return "%" + Text.escapeSqlLike(normalized) + "%";
    }

    private void validateDateRange(@Nullable LocalDate startDate, @Nullable LocalDate endDate) {
        if (startDate != null && (startDate.isBefore(MIN_SEARCH_DATE) || startDate.isAfter(MAX_SEARCH_DATE))) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "startDate must be between 1900-01-01 and 2100-12-31");
        }
        if (endDate != null && (endDate.isBefore(MIN_SEARCH_DATE) || endDate.isAfter(MAX_SEARCH_DATE))) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "endDate must be between 1900-01-01 and 2100-12-31");
        }
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "startDate must not be after endDate");
        }
    }

    private Optional<Project> findVisibleProject(
            Supplier<Optional<Project>> projectLookup,
            @Nullable UUID actorUserId
    ) {
        User actor = actorUserId != null ? authorizationService.requireActor(actorUserId) : null;
        return projectLookup.get()
                .filter(project -> authorizationService.canViewProjectForActor(actor, project))
                .map(Project::withoutOrganizationLocations);
    }

    private ProjectDetailView toProjectDetailView(Project project, boolean upcomingOnly) {
        ProjectLocationsView locationsView = buildProjectLocationsView(project, upcomingOnly);
        return ProjectDetailView.from(project, locationsView);
    }

    private ProjectLocationsView buildProjectLocationsView(Project project, boolean upcomingOnly) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Sort shiftSort = Sort.of(Sort.Order.asc("startTime"), Sort.Order.asc("id"));
        List<Shift> projectShifts = shiftService.getShiftsForProject(project.id(), shiftSort)
                .stream()
                .filter(shift -> !upcomingOnly || (shift.endTime() != null && !shift.endTime().isBefore(now)))
                .toList();
        List<ShiftView> shiftViews = shiftService.toShiftViews(projectShifts);

        Map<UUID, List<LocationShiftView>> shiftsByLocationId = shiftViews.stream()
                .filter(shift -> !shift.isVirtual() && shift.location() != null && shift.location().id() != null)
                .collect(Collectors.groupingBy(
                        shift -> shift.location().id(),
                        LinkedHashMap::new,
                        Collectors.mapping(LocationShiftView::from, Collectors.toList())
                ));

        List<LocationShiftView> virtualShifts = shiftViews.stream()
                .filter(ShiftView::isVirtual)
                .map(LocationShiftView::from)
                .toList();

        Map<UUID, Location> allLocationsById = Stream.concat(
                        (project.locations() != null ? project.locations() : List.<Location>of()).stream(),
                        shiftViews.stream()
                                .filter(shift -> !shift.isVirtual())
                                .map(ShiftView::location)
                )
                .filter(loc -> loc != null && loc.id() != null)
                .collect(Collectors.toMap(
                        Location::id,
                        Function.identity(),
                        (existing, ignored) -> existing,
                        LinkedHashMap::new
                ));

        List<LocationScheduleView> locations = allLocationsById.values().stream()
                .sorted(Comparator
                        .comparing(Location::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                        .thenComparing(Location::id, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(location -> LocationScheduleView.from(
                        location,
                        shiftsByLocationId.getOrDefault(location.id(), List.of())
                ))
                .toList();

        return new ProjectLocationsView(project.id(), locations, virtualShifts);
    }

    /**
     * Hydrates search card rows with contributions, location counts, and shift details.
     * {@code remainingSpots} and {@code upcomingShiftCount} stay shift-level and unfiltered here.
     */
    @Transactional(readOnly = true)
    @NonNull
    public Page<ProjectSearchCard> hydrateSearchCards(
            @NonNull Page<ProjectSearchCardRow> rows,
            boolean includeCoordinates
    ) {
        if (rows.isEmpty()) {
            return Page.of(List.of(), rows.getPageable(), rows.hasTotalSize() ? rows.getTotalSize() : null);
        }
        List<ProjectSearchCardRow> content = rows.getContent();
        List<UUID> projectIds = content.stream()
                .map(ProjectSearchCardRow::projectId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        List<UUID> capacityShiftIds = content.stream()
                .filter(row -> row.nextShiftId() != null && row.nextShiftCapacity() != null)
                .map(ProjectSearchCardRow::nextShiftId)
                .distinct()
                .toList();
        List<UUID> shiftProjectIds = content.stream()
                .filter(row -> row.nextShiftId() != null)
                .map(ProjectSearchCardRow::projectId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        Map<UUID, Long> bookedCountsByShiftId = shiftService.getBookedCountsByShiftIds(capacityShiftIds);
        Map<UUID, List<ProjectContributionView>> contributionsByProjectId = fetchContributionsByProjectId(projectIds);
        Map<UUID, Integer> locationCountsByProjectId = fetchCountMap(
                projectIds,
                projectRepository::countLocationsByProjectIds,
                row -> row.projectId() != null,
                ProjectLocationCount::projectId,
                ProjectLocationCount::count
        );
        Map<ShiftCountKey, Integer> upcomingShiftCounts = fetchCountMap(
                shiftProjectIds,
                projectRepository::countUpcomingShiftsByProjectIds,
                row -> row.projectId() != null,
                row -> new ShiftCountKey(row.projectId(), row.locationId()),
                ProjectShiftCount::count
        );

        return rows.map(row -> buildSearchCard(
                row,
                bookedCountsByShiftId,
                contributionsByProjectId,
                locationCountsByProjectId,
                upcomingShiftCounts,
                includeCoordinates
        ));
    }

    private <R, K> Map<K, Integer> fetchCountMap(
            List<UUID> projectIds,
            Function<List<UUID>, List<R>> query,
            Predicate<R> filter,
            Function<R, K> keyMapper,
            ToLongFunction<R> countExtractor
    ) {
        if (projectIds.isEmpty()) {
            return Map.of();
        }
        List<R> counts = query.apply(projectIds);
        if (counts == null || counts.isEmpty()) {
            return Map.of();
        }
        return counts.stream()
                .filter(filter)
                .collect(Collectors.toMap(
                        keyMapper,
                        row -> Math.toIntExact(countExtractor.applyAsLong(row)),
                        Integer::sum
                ));
    }

    private Map<UUID, List<ProjectContributionView>> fetchContributionsByProjectId(List<UUID> projectIds) {
        if (projectIds.isEmpty()) {
            return Map.of();
        }
        List<ProjectContributionRow> contributions = projectContributionRepository.findByProjectIdIn(projectIds);
        if (contributions == null || contributions.isEmpty()) {
            return Map.of();
        }
        return contributions.stream()
                .filter(contribution -> contribution.projectId() != null)
                .collect(Collectors.groupingBy(
                        ProjectContributionRow::projectId,
                        LinkedHashMap::new,
                        Collectors.mapping(ProjectContributionRow::toView, Collectors.toList())
                ));
    }

    private ProjectSearchCard buildSearchCard(
            ProjectSearchCardRow row,
            Map<UUID, Long> bookedCountsByShiftId,
            Map<UUID, List<ProjectContributionView>> contributionsByProjectId,
            Map<UUID, Integer> locationCountsByProjectId,
            Map<ShiftCountKey, Integer> upcomingShiftCounts,
            boolean includeCoordinates
    ) {
        Integer remainingSpots = row.nextShiftId() != null
                ? shiftService.computeRemainingSpots(row.nextShiftCapacity(), row.nextShiftId(), bookedCountsByShiftId)
                : null;
        OrganizationSummary organization = new OrganizationSummary(
                row.organizationId(),
                row.organizationName(),
                row.organizationWebsiteUrl(),
                row.organizationLogoUrl()
        );
        List<ProjectContributionView> contributions = contributionsByProjectId.getOrDefault(row.projectId(), List.of());
        int totalLocationCount = locationCountsByProjectId.getOrDefault(row.projectId(), 0);
        int upcomingShiftCount = row.nextShiftId() != null
                ? upcomingShiftCounts.getOrDefault(new ShiftCountKey(row.projectId(), row.locationId()), 0)
                : 0;
        ProjectSearchCard card = new ProjectSearchCard(
                row.projectId(),
                row.projectTitle(),
                row.slug(),
                row.imageUrl(),
                organization,
                row.locationId(),
                row.locationName(),
                row.locationCity(),
                row.locationTimezone(),
                row.nextShiftId(),
                row.nextShiftStart(),
                row.nextShiftEnd(),
                row.nextShiftCapacity(),
                remainingSpots,
                row.minAge(),
                row.maxGroupSize(),
                row.physicalDemand(),
                contributions,
                totalLocationCount,
                upcomingShiftCount,
                row.distanceMeters(),
                row.latitude(),
                row.longitude()
        );
        return includeCoordinates ? card : card.withoutCoordinates();
    }

    private record ShiftCountKey(UUID projectId, @Nullable UUID locationId) {
    }
}
