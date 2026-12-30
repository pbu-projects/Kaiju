package lol.pbu.kaiju.shift;

import io.micronaut.data.jdbc.runtime.JdbcOperations;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Sort;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.location.LocationRepository;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.project.ProjectRepository;
import lol.pbu.kaiju.project.ProjectStatus;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.security.Permission;
import lol.pbu.kaiju.shared.BatchInserts;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.tag.Tag;
import lol.pbu.kaiju.tag.TagRepository;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

@Singleton
public class DefaultShiftService implements ShiftService {

    private static final String SHIFT_NOT_FOUND = "Shift not found";
    private static final String SLOT_NOT_FOUND = "Slot not found";
    private static final String INSERT_SHIFT_TAGS_SQL =
            "INSERT INTO shift_tags (shift_id, tag_id) "
                    + "SELECT ?, id FROM UNNEST(?::uuid[]) AS id ON CONFLICT DO NOTHING";
    private static final Set<ProjectStatus> EDITABLE_PROJECT_STATUSES = Set.of(
            ProjectStatus.DRAFT,
            ProjectStatus.PENDING,
            ProjectStatus.ACTIVE
    );

    private final ShiftRepository shiftRepository;
    private final ShiftSlotRepository shiftSlotRepository;
    private final ProjectRepository projectRepository;
    private final LocationRepository locationRepository;
    private final TagRepository tagRepository;
    private final AuthorizationService authorizationService;
    private final JdbcOperations jdbcOperations;

    public DefaultShiftService(
            ShiftRepository shiftRepository,
            ShiftSlotRepository shiftSlotRepository,
            ProjectRepository projectRepository,
            LocationRepository locationRepository,
            TagRepository tagRepository,
            AuthorizationService authorizationService,
            JdbcOperations jdbcOperations
    ) {
        this.shiftRepository = shiftRepository;
        this.shiftSlotRepository = shiftSlotRepository;
        this.projectRepository = projectRepository;
        this.locationRepository = locationRepository;
        this.tagRepository = tagRepository;
        this.authorizationService = authorizationService;
        this.jdbcOperations = jdbcOperations;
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
        return hydratePublicActiveShifts(shiftRepository.findByIdIsNotNull(pageable));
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
        CursoredPage<ShiftPageRow> page = projectId != null
                ? shiftRepository.findByProjectId(projectId, pageable)
                : shiftRepository.findByIdIsNotNull(pageable);
        return toShiftViews(hydratePublicActiveShifts(page));
    }

    private CursoredPage<Shift> hydratePublicActiveShifts(CursoredPage<ShiftPageRow> page) {
        return PageRequests.hydrateCursoredPage(
                page,
                ShiftPageRow::id,
                shiftRepository::findByIdIn,
                Shift::id
        );
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<Shift> getShiftsForProject(@NonNull UUID projectId, @NonNull Sort sort) {
        return shiftRepository.findByProjectIdAndProjectDeletedAtIsNull(projectId, sort);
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
                resolveShiftTags(shift, batch.tagsByShiftId()),
                shift.id() != null ? batch.slotsByShiftId().getOrDefault(shift.id(), List.of()) : List.of()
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
        return new ShiftViewBatchData(
                getBookedCountsByShiftIds(capacityShiftIds),
                fetchTagsByShiftId(allShiftIds),
                fetchSlotsByShiftId(allShiftIds)
        );
    }

    private record ShiftViewBatchData(
            Map<UUID, Long> bookedCounts,
            Map<UUID, List<Tag>> tagsByShiftId,
            Map<UUID, List<ShiftSlotView>> slotsByShiftId
    ) {
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public ShiftView toShiftView(@NonNull Shift shift) {
        if (shift.id() == null) {
            return ShiftView.from(shift, null, shift.tags(), List.of());
        }
        Map<UUID, Long> bookedCounts = shift.capacity() != null
                ? getBookedCountsByShiftIds(List.of(shift.id()))
                : Map.of();
        List<ShiftSlotView> slots = getShiftSlots(shift.id());
        return toShiftView(shift, bookedCounts, shift.tags(), slots);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Map<UUID, Long> getBookedCountsByShiftIds(@NonNull List<UUID> shiftIds) {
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

    private Map<UUID, Long> fetchSlotBookedCounts(List<UUID> slotIds) {
        if (slotIds.isEmpty()) {
            return Map.of();
        }
        List<ShiftSlotSignupCount> counts = shiftSlotRepository.countActiveSignupsBySlotIds(slotIds);
        if (counts == null || counts.isEmpty()) {
            return Map.of();
        }
        return counts.stream()
                .collect(Collectors.toMap(ShiftSlotSignupCount::slotId, ShiftSlotSignupCount::count, Long::sum));
    }

    private Map<UUID, List<ShiftSlotView>> fetchSlotsByShiftId(List<UUID> shiftIds) {
        if (shiftIds.isEmpty()) {
            return Map.of();
        }
        List<ShiftSlotView> slotViews = toShiftSlotViews(shiftSlotRepository.findByShiftIdInOrderByStartTimeAscAndIdAsc(shiftIds));
        if (slotViews.isEmpty()) {
            return Map.of();
        }
        return slotViews.stream()
                .filter(slot -> slot.shiftId() != null)
                .collect(Collectors.groupingBy(
                        ShiftSlotView::shiftId,
                        LinkedHashMap::new,
                        Collectors.toList()
                ));
    }

    private List<ShiftSlotView> toShiftSlotViews(@Nullable List<ShiftSlot> slots) {
        if (slots == null || slots.isEmpty()) {
            return List.of();
        }
        List<UUID> capacitySlotIds = slots.stream()
                .filter(slot -> slot.id() != null && slot.capacity() != null)
                .map(ShiftSlot::id)
                .distinct()
                .toList();
        Map<UUID, Long> bookedCounts = fetchSlotBookedCounts(capacitySlotIds);
        return slots.stream()
                .map(slot -> toShiftSlotView(slot, bookedCounts))
                .toList();
    }

    private ShiftSlotView toShiftSlotView(ShiftSlot slot, Map<UUID, Long> bookedCounts) {
        Integer remaining = computeRemainingSpots(slot.capacity(), slot.id(), bookedCounts);
        return ShiftSlotView.from(slot, remaining);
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

    private ShiftView toShiftView(
            Shift shift,
            Map<UUID, Long> bookedCounts,
            @Nullable List<Tag> tags,
            @Nullable List<ShiftSlotView> slots
    ) {
        Integer remaining = computeRemainingSpots(shift.capacity(), shift.id(), bookedCounts);
        return ShiftView.from(shift, remaining, tags, slots);
    }

    @Override
    @Nullable
    public Integer computeRemainingSpots(
            @Nullable Integer capacity,
            @Nullable UUID entityId,
            @NonNull Map<UUID, Long> bookedCounts
    ) {
        if (capacity == null) {
            return null;
        }
        long booked = entityId != null ? bookedCounts.getOrDefault(entityId, 0L) : 0L;
        return (int) Math.max(0L, capacity - booked);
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
        return saved.withoutProjectOrganizationLocations();
    }

    @Override
    @Transactional
    @NonNull
    public Shift updateShift(@NonNull UUID id, @NonNull Shift shift, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);

        shiftRepository.lockShiftById(id);
        Shift existing = requireAuthorizedShift(id, actor);
        Project project = existing.project();

        validateShiftInvariants(shift);
        validateProjectForShift(project, shift);

        Location location = resolveLocation(shift);
        List<Tag> tags = resolveTags(shift.tags());

        Shift safeUpdate = existing.withUpdatedDetails(shift, location, tags);
        if (safeUpdate.startTime() != null
                && safeUpdate.endTime() != null
                && shiftSlotRepository.existsOutOfBoundsSlot(id, safeUpdate.startTime(), safeUpdate.endTime())) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Existing appointment slots fall outside the updated shift time window"
            );
        }
        validateCapacityNotBelowBooked(
                shift.capacity(),
                () -> getBookedCountsByShiftIds(List.of(id)).getOrDefault(id, 0L),
                "Shift capacity cannot be lower than active booked spots"
        );
        Shift updated = shiftRepository.update(safeUpdate);
        syncShiftTags(id, tags, true);
        return updated.withoutProjectOrganizationLocations();
    }

    private void syncShiftTags(UUID shiftId, List<Tag> tags, boolean replaceExisting) {
        if (replaceExisting) {
            shiftRepository.deleteShiftTags(shiftId);
        }
        List<UUID> tagIds = tags.stream()
                .map(Tag::id)
                .filter(Objects::nonNull)
                .toList();
        BatchInserts.insertJoinIds(jdbcOperations, INSERT_SHIFT_TAGS_SQL, shiftId, tagIds);
    }

    @Override
    @Transactional
    public void deleteShift(@NonNull UUID id, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);

        shiftRepository.lockShiftById(id);
        requireAuthorizedShift(id, actor);

        long count = shiftRepository.removeById(id);
        if (count == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SHIFT_NOT_FOUND);
        }
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<ShiftSlotView> getShiftSlots(@NonNull UUID shiftId) {
        return toShiftSlotViews(shiftSlotRepository.findByShiftIdOrderByStartTimeAscAndIdAsc(shiftId));
    }

    private ShiftSlotView buildShiftSlotView(ShiftSlot slot) {
        if (slot.capacity() == null || slot.id() == null) {
            return ShiftSlotView.from(slot, slot.capacity());
        }
        Map<UUID, Long> bookedCounts = fetchSlotBookedCounts(List.of(slot.id()));
        return toShiftSlotView(slot, bookedCounts);
    }

    @Override
    @Transactional
    @NonNull
    public ShiftSlotView createShiftSlot(@NonNull UUID shiftId, @NonNull ShiftSlot slot, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);
        shiftRepository.lockShiftById(shiftId);
        Shift parentShift = requireAuthorizedShift(shiftId, actor);
        validateEditableProject(parentShift.project());
        validateSlotForShift(parentShift, slot);

        ShiftSlot toSave = slot.withId(null).withShift(parentShift);
        ShiftSlot saved = shiftSlotRepository.save(toSave);
        return ShiftSlotView.from(saved, saved.capacity());
    }

    @Override
    @Transactional
    @NonNull
    public ShiftSlotView updateShiftSlot(
            @NonNull UUID shiftId,
            @NonNull UUID slotId,
            @NonNull ShiftSlot slot,
            @NonNull UUID actorUserId
    ) {
        User actor = authorizationService.requireActor(actorUserId);
        shiftRepository.lockShiftById(shiftId);
        Shift parentShift = requireAuthorizedShift(shiftId, actor);
        validateEditableProject(parentShift.project());

        ShiftSlot existing = shiftSlotRepository.findByIdAndShiftId(slotId, shiftId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SLOT_NOT_FOUND));
        validateSlotForShift(parentShift, slot);
        validateCapacityNotBelowBooked(
                slot.capacity(),
                () -> fetchSlotBookedCounts(List.of(slotId)).getOrDefault(slotId, 0L),
                "Slot capacity cannot be lower than active booked spots"
        );

        ShiftSlot toUpdate = existing.withShift(parentShift).withUpdatedDetails(
                slot.title(),
                slot.startTime(),
                slot.endTime(),
                slot.capacity(),
                slot.contributionType()
        );
        ShiftSlot updated = shiftSlotRepository.update(toUpdate);
        return buildShiftSlotView(updated);
    }

    @Override
    @Transactional
    public void deleteShiftSlot(@NonNull UUID shiftId, @NonNull UUID slotId, @NonNull UUID actorUserId) {
        User actor = authorizationService.requireActor(actorUserId);
        shiftRepository.lockShiftById(shiftId);
        Shift parentShift = requireAuthorizedShift(shiftId, actor);
        validateEditableProject(parentShift.project());

        shiftSlotRepository.findByIdAndShiftId(slotId, shiftId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SLOT_NOT_FOUND));
        if (fetchSlotBookedCounts(List.of(slotId)).getOrDefault(slotId, 0L) > 0L) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot delete an appointment slot with active volunteer signups"
            );
        }

        long deleted = shiftSlotRepository.removeByIdAndShiftId(slotId, shiftId);
        if (deleted == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SLOT_NOT_FOUND);
        }
    }

    private Shift requireAuthorizedShift(UUID shiftId, User actor) {
        Shift existing = shiftRepository.findById(shiftId).orElse(null);
        requireAuthorizedProject(existing != null ? existing.project() : null, actor, SHIFT_NOT_FOUND);
        return existing;
    }

    private void validateSlotForShift(Shift shift, ShiftSlot slot) {
        if (slot.startTime() == null || slot.endTime() == null || !slot.startTime().isBefore(slot.endTime())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Slot start time must be before end time");
        }
        if ((shift.startTime() != null && slot.startTime().isBefore(shift.startTime()))
                || (shift.endTime() != null && slot.endTime().isAfter(shift.endTime()))) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Slot times must fall within the parent shift window");
        }
        if (slot.capacity() != null && slot.capacity() < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Slot capacity must be at least 1");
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
        if (shift.timezone() != null) {
            if (shift.timezone().length() > 64) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Shift timezone must be at most 64 characters");
            }
            if (!ValidTimeZoneValidator.isValidTimeZoneId(shift.timezone())) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Timezone must be a valid IANA time zone ID");
            }
        }
    }

    private void validateEditableProject(Project project) {
        if (!EDITABLE_PROJECT_STATUSES.contains(project.status())) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Shifts can only be managed for DRAFT, PENDING, or ACTIVE projects"
            );
        }
    }

    private void validateCapacityNotBelowBooked(
            @Nullable Integer newCapacity,
            LongSupplier activeBookedCountSupplier,
            String errorPrefix
    ) {
        if (newCapacity == null) {
            return;
        }
        long activeBookedSpots = activeBookedCountSupplier.getAsLong();
        if (newCapacity < activeBookedSpots) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    errorPrefix + " (" + activeBookedSpots + ")"
            );
        }
    }

    private void validateProjectForShift(Project project, Shift shift) {
        validateEditableProject(project);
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
