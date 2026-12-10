package lol.pbu.kaiju.service;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.domain.Boundary;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.domain.ProjectContribution;
import lol.pbu.kaiju.model.AvailabilityUnit;
import lol.pbu.kaiju.model.ContributionType;
import lol.pbu.kaiju.repository.BoundaryRepository;
import lol.pbu.kaiju.repository.LocationRepository;
import lol.pbu.kaiju.repository.ProjectContributionRepository;
import lol.pbu.kaiju.repository.ProjectRepository;
import lol.pbu.kaiju.util.LocationTimezones;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Geometry;

import java.util.HashSet;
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

    private final ProjectRepository projectRepository;
    private final LocationRepository locationRepository;
    private final BoundaryRepository boundaryRepository;
    private final ProjectContributionRepository projectContributionRepository;

    public ProjectRelationService(
            ProjectRepository projectRepository,
            LocationRepository locationRepository,
            BoundaryRepository boundaryRepository,
            ProjectContributionRepository projectContributionRepository
    ) {
        this.projectRepository = projectRepository;
        this.locationRepository = locationRepository;
        this.boundaryRepository = boundaryRepository;
        this.projectContributionRepository = projectContributionRepository;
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
            String normalizedTitle = Location.normalizeText(item.title());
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
        List<Location> domainLocations = project.locations() != null
                ? LocationTimezones.resolveNewLocations(locationRepository, project.locations())
                : List.of();
        List<Boundary> domainBoundaries = project.boundaries() != null ? project.boundaries() : List.of();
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
        List<Location> existingLocations = existing.locations() != null ? existing.locations() : List.of();
        List<Boundary> existingBoundaries = existing.boundaries() != null ? existing.boundaries() : List.of();
        List<ProjectContribution> existingContributions = existing.contributions() != null ? existing.contributions() : List.of();

        List<Location> domainLocations = resolveRequestedLocations(requested.locations(), existingLocations);
        List<Boundary> domainBoundaries = resolveRequestedBoundaries(requested.boundaries(), existingBoundaries);
        List<ProjectContribution> domainContributions = requested.contributions() != null
                ? normalizeContributions(requested.contributions())
                : existingContributions;

        boolean locationsModified = !hasSameItems(
                requested.locations(),
                domainLocations,
                existingLocations,
                ProjectRelationService::samePersistedOrSemanticLocation
        );
        boolean boundariesModified = !hasSameItems(
                requested.boundaries(),
                domainBoundaries,
                existingBoundaries,
                ProjectRelationService::samePersistedOrSemanticBoundary
        );
        boolean contributionsModified = !hasSameItems(
                requested.contributions(),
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

    private List<Location> resolveRequestedLocations(
            @Nullable List<Location> requestedLocations,
            List<Location> existingLocations
    ) {
        if (requestedLocations == null) {
            return existingLocations;
        }
        return matchExistingRelations(
                requestedLocations,
                existingLocations,
                Location::id,
                loc -> LocationTimezones.withResolvedTimezone(locationRepository, loc),
                ProjectRelationService::sameSemanticLocation
        );
    }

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
                        locationRepository::save,
                        projectRepository::deleteProjectLocations,
                        projectRepository::addProjectLocation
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
                        boundaryRepository::save,
                        projectRepository::deleteProjectBoundaries,
                        projectRepository::addProjectBoundary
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
        return resolvedContributions.stream()
                .map(item -> projectContributionRepository.save(item.withProject(owner)))
                .toList();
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
        List<T> persisted = resolved.stream()
                .map(item -> store.idExtractor().apply(item) == null ? store.repositorySaver().apply(item) : item)
                .toList();
        if (!existing.isEmpty()) {
            store.deleteAllForProject().accept(projectId);
        }
        persisted.stream()
                .map(store.idExtractor())
                .filter(Objects::nonNull)
                .forEach(relationId -> store.addRelationForProject().accept(projectId, relationId));
        return persisted;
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
                        Location.normalizeText(a.accessibilityNotes()),
                        Location.normalizeText(b.accessibilityNotes())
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
                && Objects.equals(Location.normalizeText(a.title()), Location.normalizeText(b.title()))
                && Objects.equals(Location.normalizeText(a.description()), Location.normalizeText(b.description()));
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
            UnaryOperator<T> repositorySaver,
            Consumer<UUID> deleteAllForProject,
            BiConsumer<UUID, UUID> addRelationForProject
    ) {
    }

    private record ContributionKey(ContributionType contributionType, @Nullable String title) {
    }
}
