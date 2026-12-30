package lol.pbu.kaiju.project;

import io.micronaut.data.jdbc.runtime.JdbcOperations;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.boundary.Boundary;
import lol.pbu.kaiju.boundary.BoundaryRepository;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.location.LocationRepository;
import lol.pbu.kaiju.location.LocationTimezones;
import lol.pbu.kaiju.shared.BatchInserts;
import lol.pbu.kaiju.shared.Text;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Geometry;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;

@Singleton
public class ProjectRelationService {

    private static final String INSERT_PROJECT_LOCATIONS_SQL =
            "INSERT INTO project_locations (project_id, location_id) "
                    + "SELECT ?, id FROM UNNEST(?::uuid[]) AS id ON CONFLICT DO NOTHING";
    private static final String INSERT_PROJECT_BOUNDARIES_SQL =
            "INSERT INTO project_boundaries (project_id, boundary_id) "
                    + "SELECT ?, id FROM UNNEST(?::uuid[]) AS id ON CONFLICT DO NOTHING";

    private final ProjectRepository projectRepository;
    private final LocationRepository locationRepository;
    private final BoundaryRepository boundaryRepository;
    private final ProjectContributionRepository projectContributionRepository;
    private final JdbcOperations jdbcOperations;

    public ProjectRelationService(
            ProjectRepository projectRepository,
            LocationRepository locationRepository,
            BoundaryRepository boundaryRepository,
            ProjectContributionRepository projectContributionRepository,
            JdbcOperations jdbcOperations
    ) {
        this.projectRepository = projectRepository;
        this.locationRepository = locationRepository;
        this.boundaryRepository = boundaryRepository;
        this.projectContributionRepository = projectContributionRepository;
        this.jdbcOperations = jdbcOperations;
    }

    public void validateContributions(@Nullable List<ProjectContribution> contributions) {
        if (contributions == null) {
            return;
        }
        Set<ContributionKey> seenKeys = new HashSet<>();
        contributions.forEach(item -> {
            if (item == null || item.contributionType() == null) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Contribution type is required");
            }
            String normalizedTitle = Text.normalize(item.title());
            if (!seenKeys.add(new ContributionKey(item.contributionType(), normalizedTitle))) {
                String titleDetail = normalizedTitle != null ? " and title " + normalizedTitle : "";
                throw new HttpStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Duplicate project contribution for type " + item.contributionType() + titleDetail
                );
            }
        });
    }

    @Transactional(readOnly = true)
    @NonNull
    public PreparedRelations prepareForCreate(@NonNull Project project) {
        List<Location> requestedLocations = project.locations();
        List<Location> domainLocations = requestedLocations != null
                ? LocationTimezones.resolveNewLocations(jdbcOperations, requestedLocations)
                : List.of();
        List<Boundary> domainBoundaries = nonNullList(project.boundaries());
        List<ProjectContribution> domainContributions = normalizeContributions(project.contributions());
        return new PreparedRelations(
                domainLocations,
                domainBoundaries,
                domainContributions,
                List.of(),
                List.of(),
                List.of(),
                !domainLocations.isEmpty(),
                !domainBoundaries.isEmpty(),
                !domainContributions.isEmpty()
        );
    }

    @Transactional(readOnly = true)
    @NonNull
    public PreparedRelations prepareForUpdate(@NonNull Project existing, @NonNull Project requested) {
        List<Location> existingLocations = nonNullList(existing.locations());
        List<Boundary> existingBoundaries = nonNullList(existing.boundaries());
        List<ProjectContribution> existingContributions = nonNullList(existing.contributions());

        List<Location> requestedLocations = requested.locations();
        List<Boundary> requestedBoundaries = requested.boundaries();
        List<ProjectContribution> requestedContributions = requested.contributions();

        List<Location> domainLocations = resolveRequestedLocations(requestedLocations, existingLocations);
        List<Boundary> domainBoundaries = resolveRequestedBoundaries(requestedBoundaries, existingBoundaries);
        List<ProjectContribution> domainContributions = requestedContributions != null
                ? normalizeContributions(requestedContributions)
                : existingContributions;

        boolean locationsModified = !hasSameItems(
                requestedLocations,
                domainLocations,
                existingLocations,
                ProjectRelationService::samePersistedOrSemanticLocation
        );
        boolean boundariesModified = !hasSameItems(
                requestedBoundaries,
                domainBoundaries,
                existingBoundaries,
                ProjectRelationService::samePersistedOrSemanticBoundary
        );
        boolean contributionsModified = !hasSameItems(
                requestedContributions,
                domainContributions,
                existingContributions,
                ProjectRelationService::sameContribution
        );

        return new PreparedRelations(
                domainLocations,
                domainBoundaries,
                domainContributions,
                existingLocations,
                existingBoundaries,
                existingContributions,
                locationsModified,
                boundariesModified,
                contributionsModified
        );
    }

    @Transactional
    @NonNull
    public SyncedRelations syncRelations(
            @NonNull UUID projectId,
            @NonNull Project requested,
            @NonNull PreparedRelations prepared
    ) {
        List<Location> syncedLocations = syncProjectLocations(
                projectId,
                requested.locations(),
                prepared.locations(),
                prepared.existingLocations(),
                prepared.locationsModified()
        );
        List<Boundary> syncedBoundaries = syncProjectBoundaries(
                projectId,
                requested.boundaries(),
                prepared.boundaries(),
                prepared.existingBoundaries(),
                prepared.boundariesModified()
        );
        List<ProjectContribution> syncedContributions = syncProjectContributions(
                projectId,
                requested.contributions(),
                prepared.contributions(),
                prepared.existingContributions(),
                prepared.contributionsModified()
        );
        return new SyncedRelations(syncedLocations, syncedBoundaries, syncedContributions);
    }

    @NonNull
    private static <T> List<T> nonNullList(@Nullable List<T> items) {
        return items != null ? items : List.of();
    }

    @NonNull
    private List<ProjectContribution> normalizeContributions(@Nullable List<ProjectContribution> contributions) {
        if (contributions == null) {
            return List.of();
        }
        return contributions.stream()
                .map(item -> ProjectContribution.forCreation(
                        item.contributionType(),
                        item.availabilityUnit() != null ? item.availabilityUnit() : AvailabilityUnit.SPOT,
                        item.title(),
                        item.description()
                ))
                .toList();
    }

    @NonNull
    private List<Location> resolveRequestedLocations(
            @Nullable List<Location> requestedLocations,
            List<Location> existingLocations
    ) {
        if (requestedLocations == null) {
            return existingLocations;
        }
        List<Location> resolved = LocationTimezones.resolveNewLocations(jdbcOperations, requestedLocations);
        return matchExistingRelations(
                resolved,
                existingLocations,
                Location::id,
                UnaryOperator.identity(),
                ProjectRelationService::sameSemanticLocation
        );
    }

    @NonNull
    private List<Boundary> resolveRequestedBoundaries(
            @Nullable List<Boundary> requestedBoundaries,
            List<Boundary> existingBoundaries
    ) {
        if (requestedBoundaries == null) {
            return existingBoundaries;
        }
        return matchExistingRelations(
                requestedBoundaries,
                existingBoundaries,
                Boundary::id,
                UnaryOperator.identity(),
                ProjectRelationService::sameSemanticBoundary
        );
    }

    private <T> List<T> matchExistingRelations(
            List<T> requested,
            List<T> existing,
            Function<T, UUID> idExtractor,
            UnaryOperator<T> normalizer,
            BiPredicate<T, T> semanticEquals
    ) {
        Set<Integer> usedIndices = new HashSet<>();
        return requested.stream()
                .map(item -> matchOrNormalize(item, existing, usedIndices, idExtractor, normalizer, semanticEquals))
                .toList();
    }

    private <T> T matchOrNormalize(
            T item,
            List<T> existing,
            Set<Integer> usedIndices,
            Function<T, UUID> idExtractor,
            UnaryOperator<T> normalizer,
            BiPredicate<T, T> semanticEquals
    ) {
        if (idExtractor.apply(item) != null) {
            return item;
        }
        T normalized = normalizer.apply(item);
        OptionalInt matchIndex = IntStream.range(0, existing.size())
                .filter(idx -> !usedIndices.contains(idx))
                .filter(idx -> semanticEquals.test(normalized, existing.get(idx)))
                .findFirst();
        if (matchIndex.isPresent()) {
            int idx = matchIndex.getAsInt();
            usedIndices.add(idx);
            return existing.get(idx);
        }
        return normalized;
    }

    private <T> boolean hasSameItems(
            @Nullable List<T> requested,
            List<T> resolved,
            List<T> existing,
            BiPredicate<T, T> sameItem
    ) {
        if (requested == null) {
            return true;
        }
        if (resolved.size() != existing.size()) {
            return false;
        }
        Set<Integer> matchedIndices = new HashSet<>();
        return resolved.stream().allMatch(item -> {
            OptionalInt matchIndex = IntStream.range(0, existing.size())
                    .filter(idx -> !matchedIndices.contains(idx))
                    .filter(idx -> sameItem.test(item, existing.get(idx)))
                    .findFirst();
            if (matchIndex.isEmpty()) {
                return false;
            }
            matchedIndices.add(matchIndex.getAsInt());
            return true;
        });
    }

    private List<Location> syncProjectLocations(
            UUID projectId,
            @Nullable List<Location> requestedLocations,
            List<Location> resolvedLocations,
            List<Location> existingLocations,
            boolean changed
    ) {
        return syncProjectRelations(
                projectId,
                requestedLocations,
                resolvedLocations,
                existingLocations,
                changed,
                new RelationStore<>(
                        Location::id,
                        locationRepository::saveAll,
                        projectRepository::deleteProjectLocations,
                        (pid, locationIds) -> BatchInserts.insertJoinIds(
                                jdbcOperations, INSERT_PROJECT_LOCATIONS_SQL, pid, locationIds
                        )
                )
        );
    }

    private List<Boundary> syncProjectBoundaries(
            UUID projectId,
            @Nullable List<Boundary> requestedBoundaries,
            List<Boundary> resolvedBoundaries,
            List<Boundary> existingBoundaries,
            boolean changed
    ) {
        return syncProjectRelations(
                projectId,
                requestedBoundaries,
                resolvedBoundaries,
                existingBoundaries,
                changed,
                new RelationStore<>(
                        Boundary::id,
                        boundaryRepository::saveAll,
                        projectRepository::deleteProjectBoundaries,
                        (pid, boundaryIds) -> BatchInserts.insertJoinIds(
                                jdbcOperations, INSERT_PROJECT_BOUNDARIES_SQL, pid, boundaryIds
                        )
                )
        );
    }

    private List<ProjectContribution> syncProjectContributions(
            UUID projectId,
            @Nullable List<ProjectContribution> requestedContributions,
            List<ProjectContribution> resolvedContributions,
            List<ProjectContribution> existingContributions,
            boolean changed
    ) {
        if (requestedContributions == null || !changed) {
            return existingContributions;
        }
        if (!existingContributions.isEmpty()) {
            projectContributionRepository.deleteByProjectId(projectId);
        }
        if (resolvedContributions.isEmpty()) {
            return List.of();
        }
        Project owner = Project.forId(projectId);
        List<ProjectContribution> toSave = resolvedContributions.stream()
                .map(item -> item.withProject(owner))
                .toList();
        return projectContributionRepository.saveAll(toSave);
    }

    private <T> List<T> syncProjectRelations(
            UUID projectId,
            @Nullable List<T> requested,
            List<T> resolved,
            List<T> existing,
            boolean changed,
            RelationStore<T> store
    ) {
        if (requested == null || !changed) {
            return existing;
        }
        List<T> persisted = persistNewRelations(resolved, store);
        if (!existing.isEmpty()) {
            store.deleteAllForProject().accept(projectId);
        }
        List<UUID> relationIds = persisted.stream()
                .map(store.idExtractor())
                .filter(Objects::nonNull)
                .toList();
        if (!relationIds.isEmpty()) {
            store.addRelationsForProject().accept(projectId, relationIds);
        }
        return persisted;
    }

    private <T> List<T> persistNewRelations(List<T> resolved, RelationStore<T> store) {
        List<T> toInsert = resolved.stream()
                .filter(item -> store.idExtractor().apply(item) == null)
                .toList();
        if (toInsert.isEmpty()) {
            return resolved;
        }
        List<T> saved = store.repositoryBatchSaver().apply(toInsert);
        if (saved.size() != toInsert.size()) {
            throw new IllegalStateException(
                    "Expected " + toInsert.size() + " saved relations, got " + saved.size()
            );
        }
        Iterator<T> savedIterator = saved.iterator();
        return resolved.stream()
                .map(item -> store.idExtractor().apply(item) == null ? savedIterator.next() : item)
                .toList();
    }

    private static boolean samePersistedOrSemanticLocation(Location a, Location b) {
        if (a.id() != null && b.id() != null) {
            return Objects.equals(a.id(), b.id());
        }
        return sameSemanticLocation(a, b);
    }

    private static boolean sameSemanticLocation(Location a, Location b) {
        return Objects.equals(a.name(), b.name())
                && Objects.equals(a.addressLine(), b.addressLine())
                && Objects.equals(a.city(), b.city())
                && Objects.equals(a.stateProvince(), b.stateProvince())
                && Objects.equals(a.postalCode(), b.postalCode())
                && Objects.equals(a.countryCode(), b.countryCode())
                && sameGeometry(a.geom(), b.geom())
                && Objects.equals(
                        LocationTimezones.normalizeTimezone(a.timezone()),
                        LocationTimezones.normalizeTimezone(b.timezone())
                )
                && Objects.equals(
                        Text.normalize(a.accessibilityNotes()),
                        Text.normalize(b.accessibilityNotes())
                );
    }

    private static boolean samePersistedOrSemanticBoundary(Boundary a, Boundary b) {
        if (a.id() != null && b.id() != null) {
            return Objects.equals(a.id(), b.id());
        }
        return sameSemanticBoundary(a, b);
    }

    private static boolean sameSemanticBoundary(Boundary a, Boundary b) {
        return Objects.equals(a.name(), b.name()) && sameGeometry(a.geom(), b.geom());
    }

    private static boolean sameContribution(ProjectContribution a, ProjectContribution b) {
        return a.contributionType() == b.contributionType()
                && a.availabilityUnit() == b.availabilityUnit()
                && Objects.equals(Text.normalize(a.title()), Text.normalize(b.title()))
                && Objects.equals(Text.normalize(a.description()), Text.normalize(b.description()));
    }

    private static boolean sameGeometry(@Nullable Geometry a, @Nullable Geometry b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.equalsExact(b);
    }

    public record PreparedRelations(
            @NonNull List<Location> locations,
            @NonNull List<Boundary> boundaries,
            @NonNull List<ProjectContribution> contributions,
            @NonNull List<Location> existingLocations,
            @NonNull List<Boundary> existingBoundaries,
            @NonNull List<ProjectContribution> existingContributions,
            boolean locationsModified,
            boolean boundariesModified,
            boolean contributionsModified
    ) {
    }

    public record SyncedRelations(
            @NonNull List<Location> locations,
            @NonNull List<Boundary> boundaries,
            @NonNull List<ProjectContribution> contributions
    ) {
    }

    private record RelationStore<T>(
            Function<T, UUID> idExtractor,
            UnaryOperator<List<T>> repositoryBatchSaver,
            Consumer<UUID> deleteAllForProject,
            BiConsumer<UUID, List<UUID>> addRelationsForProject
    ) {
    }

    private record ContributionKey(ContributionType contributionType, @Nullable String title) {
    }
}
