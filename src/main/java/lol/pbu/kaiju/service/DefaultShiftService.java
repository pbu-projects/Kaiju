package lol.pbu.kaiju.service;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.domain.Shift;
import lol.pbu.kaiju.domain.Tag;
import lol.pbu.kaiju.domain.User;
import lol.pbu.kaiju.model.ProjectStatus;
import lol.pbu.kaiju.model.ShiftSignupCount;
import lol.pbu.kaiju.model.ShiftTagRow;
import lol.pbu.kaiju.model.ShiftView;
import lol.pbu.kaiju.model.VerificationStatus;
import lol.pbu.kaiju.repository.LocationRepository;
import lol.pbu.kaiju.repository.ProjectRepository;
import lol.pbu.kaiju.repository.ShiftRepository;
import lol.pbu.kaiju.repository.TagRepository;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.security.Permission;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Singleton
public class DefaultShiftService implements ShiftService {

    private static final String SHIFT_NOT_FOUND = "Shift not found";
    private static final List<VerificationStatus> HIDDEN_ORG_STATUSES =
            List.of(VerificationStatus.SUSPENDED, VerificationStatus.REVOKED);

    private final ShiftRepository shiftRepository;
    private final ProjectRepository projectRepository;
    private final LocationRepository locationRepository;
    private final TagRepository tagRepository;
    private final AuthorizationService authorizationService;

    public DefaultShiftService(
            ShiftRepository shiftRepository,
            ProjectRepository projectRepository,
            LocationRepository locationRepository,
            TagRepository tagRepository,
            AuthorizationService authorizationService
    ) {
        this.shiftRepository = shiftRepository;
        this.projectRepository = projectRepository;
        this.locationRepository = locationRepository;
        this.tagRepository = tagRepository;
        this.authorizationService = authorizationService;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Shift> getShifts(@NonNull CursoredPageable pageable) {
        return shiftRepository.findByProjectDeletedAtIsNull(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<Shift> getActiveShifts(@NonNull CursoredPageable pageable) {
        return shiftRepository
                .findByProjectStatusAndProjectDeletedAtIsNullAndProjectOrganizationIsPublicTrueAndProjectOrganizationVerificationStatusNotIn(
                        ProjectStatus.ACTIVE,
                        HIDDEN_ORG_STATUSES,
                        pageable
                );
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<ShiftView> getShiftViews(@Nullable UUID projectId, @NonNull CursoredPageable pageable) {
        CursoredPage<Shift> page = projectId != null
                ? shiftRepository.findByProjectIdAndProjectDeletedAtIsNull(projectId, pageable)
                : shiftRepository.findByProjectDeletedAtIsNull(pageable);
        return toShiftViews(page);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<ShiftView> getActiveShiftViews(@Nullable UUID projectId, @NonNull CursoredPageable pageable) {
        CursoredPage<Shift> page = projectId != null
                ? shiftRepository
                        .findByProjectIdAndProjectStatusAndProjectDeletedAtIsNullAndProjectOrganizationIsPublicTrueAndProjectOrganizationVerificationStatusNotIn(
                                projectId,
                                ProjectStatus.ACTIVE,
                                HIDDEN_ORG_STATUSES,
                                pageable
                        )
                : shiftRepository
                        .findByProjectStatusAndProjectDeletedAtIsNullAndProjectOrganizationIsPublicTrueAndProjectOrganizationVerificationStatusNotIn(
                                ProjectStatus.ACTIVE,
                                HIDDEN_ORG_STATUSES,
                                pageable
                        );
        return toShiftViews(page);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<ShiftView> toShiftViews(@NonNull CursoredPage<Shift> page) {
        ShiftViewBatchData batch = loadShiftViewBatchData(page.getContent());
        return page.map(shift -> toShiftView(shift, batch));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<ShiftView> toShiftViews(@NonNull List<Shift> shifts) {
        if (shifts.isEmpty()) {
            return List.of();
        }
        ShiftViewBatchData batch = loadShiftViewBatchData(shifts);
        return shifts.stream()
                .map(shift -> toShiftView(shift, batch))
                .toList();
    }

    private ShiftView toShiftView(Shift shift, ShiftViewBatchData batch) {
        return toShiftView(
                shift,
                batch.bookedCounts(),
                resolveShiftTags(shift, batch.tagsByShiftId())
        );
    }

    private ShiftViewBatchData loadShiftViewBatchData(List<Shift> shifts) {
        List<UUID> allShiftIds = shifts.stream()
                .map(Shift::id)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        List<UUID> capacityShiftIds = shifts.stream()
                .filter(shift -> shift.id() != null && shift.capacity() != null)
                .map(Shift::id)
                .distinct()
                .toList();
        return new ShiftViewBatchData(fetchBookedCounts(capacityShiftIds), fetchTagsByShiftId(allShiftIds));
    }

    private record ShiftViewBatchData(
            Map<UUID, Long> bookedCounts,
            Map<UUID, List<Tag>> tagsByShiftId
    ) {
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public ShiftView toShiftView(@NonNull Shift shift) {
        if (shift.capacity() == null || shift.id() == null) {
            return ShiftView.from(shift, null);
        }
        Map<UUID, Long> bookedCounts = fetchBookedCounts(List.of(shift.id()));
        return toShiftView(shift, bookedCounts, shift.tags());
    }

    private Map<UUID, Long> fetchBookedCounts(List<UUID> shiftIds) {
        if (shiftIds.isEmpty()) {
            return Map.of();
        }
        List<ShiftSignupCount> counts = shiftRepository.countActiveSignupsByShiftIds(shiftIds);
        if (counts == null || counts.isEmpty()) {
            return Map.of();
        }
        return counts.stream()
                .collect(Collectors.toMap(ShiftSignupCount::shiftId, ShiftSignupCount::count, Long::sum));
    }

    private Map<UUID, List<Tag>> fetchTagsByShiftId(List<UUID> shiftIds) {
        if (shiftIds.isEmpty()) {
            return Map.of();
        }
        List<ShiftTagRow> rows = shiftRepository.findTagsByShiftIds(shiftIds);
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        return rows.stream()
                .collect(Collectors.groupingBy(
                        ShiftTagRow::shiftId,
                        Collectors.mapping(row -> new Tag(row.tagId(), row.tagName()), Collectors.toList())
                ));
    }

    private List<Tag> resolveShiftTags(Shift shift, Map<UUID, List<Tag>> tagsByShiftId) {
        if (shift.id() != null && tagsByShiftId.containsKey(shift.id())) {
            return tagsByShiftId.get(shift.id());
        }
        return shift.tags() != null ? shift.tags() : List.of();
    }

    private ShiftView toShiftView(Shift shift, Map<UUID, Long> bookedCounts, @Nullable List<Tag> tags) {
        if (shift.capacity() == null) {
            return ShiftView.from(shift, null, tags);
        }
        long booked = shift.id() != null ? bookedCounts.getOrDefault(shift.id(), 0L) : 0L;
        int remaining = (int) Math.max(0L, shift.capacity() - booked);
        return ShiftView.from(shift, remaining, tags);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<Shift> getShiftById(@NonNull UUID id) {
        return shiftRepository.findByIdAndProjectDeletedAtIsNull(id);
    }

    @Override
    @Transactional
    @NonNull
    public Shift createShift(@NonNull Shift shift, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);

        if (shift.project() == null || shift.project().id() == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Project is required");
        }

        Project foundProject = projectRepository.findById(shift.project().id()).orElse(null);
        Project project = requireAuthorizedProject(foundProject, actor, "Project not found");

        validateShiftInvariants(shift);
        validateProjectForShift(project, shift);

        Location location = resolveLocation(shift);
        List<Tag> tags = resolveTags(shift.tags());

        Shift toSave = shift.withCreationDetails(project, location, tags);
        Shift saved = shiftRepository.save(toSave);
        syncShiftTags(saved.id(), tags, false);
        return saved;
    }

    @Override
    @Transactional
    @NonNull
    public Shift updateShift(@NonNull UUID id, @NonNull Shift shift, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);

        Shift existing = shiftRepository.findById(id).orElse(null);
        Project project = requireAuthorizedProject(existing != null ? existing.project() : null, actor, SHIFT_NOT_FOUND);

        validateShiftInvariants(shift);
        validateProjectForShift(project, shift);

        Location location = resolveLocation(shift);
        List<Tag> tags = resolveTags(shift.tags());

        Shift safeUpdate = existing.withUpdatedDetails(shift, location, tags);
        Shift updated = shiftRepository.update(safeUpdate);
        syncShiftTags(id, tags, true);
        return updated;
    }

    private void syncShiftTags(UUID shiftId, List<Tag> tags, boolean replaceExisting) {
        if (replaceExisting) {
            shiftRepository.deleteShiftTags(shiftId);
        }
        tags.stream()
                .map(Tag::id)
                .filter(Objects::nonNull)
                .forEach(tagId -> shiftRepository.addShiftTag(shiftId, tagId));
    }

    @Override
    @Transactional
    public void deleteShift(@NonNull UUID id, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);

        Shift existing = shiftRepository.findById(id).orElse(null);
        requireAuthorizedProject(existing != null ? existing.project() : null, actor, SHIFT_NOT_FOUND);

        long count = shiftRepository.removeById(id);
        if (count == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SHIFT_NOT_FOUND);
        }
    }

    private Project requireAuthorizedProject(
            @Nullable Project project,
            User actor,
            String missingMessage
    ) {
        if (project == null) {
            if (!actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
                throw new HttpStatusException(HttpStatus.FORBIDDEN, "Forbidden: You do not have permission to manage shifts for this project");
            }
            throw new HttpStatusException(HttpStatus.NOT_FOUND, missingMessage);
        }
        authorizationService.authorizeShiftManagement(actor, project);
        if (project.deletedAt() != null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, missingMessage);
        }
        return project;
    }

    private void validateShiftInvariants(Shift shift) {
        if (shift.startTime() != null && shift.endTime() != null && !shift.startTime().isBefore(shift.endTime())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Shift start time must be before end time");
        }
        if (shift.capacity() != null && shift.capacity() < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Shift capacity must be at least 1");
        }
    }

    private void validateProjectForShift(Project project, Shift shift) {
        if (project.status() != ProjectStatus.ACTIVE) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Shifts can only be managed for ACTIVE projects");
        }
        if (shift.location() != null && !isLocationAllowedForProject(project, shift.location().id())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Shift location must belong to the project's locations");
        }
    }

    private boolean isLocationAllowedForProject(Project project, UUID locationId) {
        if (locationId == null) {
            return false;
        }
        if (project.locations() != null && !project.locations().isEmpty()) {
            return project.locations().stream()
                    .anyMatch(loc -> Objects.equals(loc.id(), locationId));
        }
        return projectRepository.hasProjectLocation(project.id(), locationId);
    }

    @Nullable
    private Location resolveLocation(Shift shift) {
        if (shift.isVirtual() || shift.location() == null) {
            return null;
        }
        UUID locationId = shift.location().id();
        if (locationId == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Location is required");
        }
        return locationRepository.findById(locationId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "Location not found"));
    }

    private List<Tag> resolveTags(@Nullable List<Tag> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        List<UUID> tagIds = tags.stream()
                .map(Tag::id)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (tagIds.isEmpty()) {
            return List.of();
        }
        List<Tag> resolvedTags = tagRepository.findByIdIn(tagIds);
        if (resolvedTags.size() != tagIds.size()) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Tag not found");
        }
        return resolvedTags;
    }
}
