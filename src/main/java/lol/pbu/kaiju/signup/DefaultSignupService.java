package lol.pbu.kaiju.signup;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.notification.NotificationService;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.project.ProjectStatus;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.security.Permission;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.shift.Shift;
import lol.pbu.kaiju.shift.ShiftRepository;
import lol.pbu.kaiju.shift.ShiftSlot;
import lol.pbu.kaiju.shift.ShiftSlotRepository;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Singleton
public class DefaultSignupService implements SignupService {

    private static final String SHIFT_NOT_FOUND = "Shift not found";
    private static final String SLOT_NOT_FOUND = "Shift slot not found";
    private static final String SIGNUP_NOT_FOUND = "Signup not found.";
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    private static final int MAX_MANAGEMENT_TOKEN_LENGTH = 256;

    private final ShiftRepository shiftRepository;
    private final ShiftSlotRepository shiftSlotRepository;
    private final ShiftSignupRepository shiftSignupRepository;
    private final AuthorizationService authorizationService;
    private final ManagementTokenService managementTokenService;
    private final NotificationService notificationService;
    private final SignupResendService signupResendService;

    public DefaultSignupService(
            ShiftRepository shiftRepository,
            ShiftSlotRepository shiftSlotRepository,
            ShiftSignupRepository shiftSignupRepository,
            AuthorizationService authorizationService,
            ManagementTokenService managementTokenService,
            NotificationService notificationService,
            SignupResendService signupResendService
    ) {
        this.shiftRepository = shiftRepository;
        this.shiftSlotRepository = shiftSlotRepository;
        this.shiftSignupRepository = shiftSignupRepository;
        this.authorizationService = authorizationService;
        this.managementTokenService = managementTokenService;
        this.notificationService = notificationService;
        this.signupResendService = signupResendService;
    }

    @Override
    @Transactional
    @NonNull
    public BookingResult createSignup(
            @NonNull UUID shiftId,
            @NonNull CreateShiftSignupRequest request,
            @Nullable UUID actorUserId,
            @Nullable String idempotencyKey
    ) {
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        User actor = resolveAndValidateCaller(actorUserId, request);

        shiftRepository.lockProjectForShareByShiftId(shiftId);
        shiftRepository.lockShiftById(shiftId);
        Shift shift = shiftRepository.findById(shiftId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SHIFT_NOT_FOUND));
        Project project = shift.project();
        if (project == null || project.deletedAt() != null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SHIFT_NOT_FOUND);
        }

        validateShiftEligibility(actorUserId, project, shift);
        ShiftSlot slot = lockAndLoadSlot(shiftId, request.slotId());
        if (slot != null && (slot.endTime() == null || !slot.endTime().isAfter(OffsetDateTime.now(ZoneOffset.UTC)))) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Cannot sign up for a shift slot that has already ended.");
        }

        if (normalizedKey != null) {
            Optional<ShiftSignup> existing = shiftSignupRepository.findByShiftIdAndIdempotencyKey(shiftId, normalizedKey);
            if (existing.isPresent()) {
                return handleIdempotencyReplay(existing.get(), actor, request);
            }
        }

        int groupSize = validateGroupSize(project, request.groupSize());
        ensureNoDuplicateSignup(shiftId, slot, actor, request);
        ensureCapacityAvailable(shift, slot, groupSize);

        String rawToken = null;
        ShiftSignup signup;
        if (actor != null) {
            signup = ShiftSignup.forUser(shift, slot, actor, groupSize, normalizedKey);
        } else {
            rawToken = managementTokenService.generateToken();
            String tokenHash = managementTokenService.hashToken(rawToken);
            signup = ShiftSignup.forGuest(
                    shift,
                    slot,
                    request.guestName(),
                    request.guestEmail(),
                    groupSize,
                    normalizedKey,
                    tokenHash
            );
        }
        ShiftSignup saved = shiftSignupRepository.save(signup);
        notificationService.queueBookingConfirmation(saved, rawToken);
        notificationService.queueOrganizerSignupAlerts(saved);
        return new BookingResult(ShiftSignupView.from(saved, rawToken), false);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public ManagedSignupView getManagedSignup(@Nullable String token) {
        String tokenHash = requireTokenHash(token);
        ShiftSignup signup = loadManagedSignup(tokenHash);
        return ManagedSignupView.from(signup);
    }

    @Override
    @Transactional
    @NonNull
    public ManagedSignupView cancelManagedSignup(@Nullable String token) {
        String tokenHash = requireTokenHash(token);
        UUID signupId = shiftSignupRepository.findActiveSignupIdByTokenHash(tokenHash)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND));
        if (shiftSignupRepository.lockSignupByIdForUpdate(signupId).isEmpty()) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND);
        }
        ShiftSignup signup = loadVisibleManagedSignup(signupId);
        if (signup.user() != null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND);
        }
        return ManagedSignupView.from(cancelLockedSignup(signup));
    }

    @Override
    @Transactional
    @NonNull
    public ShiftSignup cancelUserSignup(@NonNull UUID signupId, @NonNull UUID actorUserId) {
        authorizationService.requireActor(actorUserId);
        if (shiftSignupRepository.lockByIdAndUserIdForUpdate(signupId, actorUserId).isEmpty()) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND);
        }
        ShiftSignup signup = shiftSignupRepository.findByIdAndUserId(signupId, actorUserId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND));
        if (signup.shift() == null || signup.shift().project() == null || signup.shift().project().deletedAt() != null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND);
        }
        return cancelLockedSignup(signup);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public List<ShiftRosterEntryView> getShiftRoster(
            @NonNull UUID shiftId,
            @Nullable SignupStatus status,
            @NonNull UUID actorUserId
    ) {
        User actor = authorizationService.requireActor(actorUserId);
        requireAuthorizedManagedShift(shiftId, actor);
        List<ShiftSignup> signups = status != null
                ? shiftSignupRepository.findByShiftIdAndStatusOrderByCreatedAtAscAndIdAsc(shiftId, status)
                : shiftSignupRepository.findByShiftIdOrderByCreatedAtAscAndIdAsc(shiftId);
        return signups.stream()
                .map(ShiftRosterEntryView::from)
                .toList();
    }

    @Override
    @Transactional
    @NonNull
    public ShiftRosterEntryView removeShiftSignup(
            @NonNull UUID shiftId,
            @NonNull UUID signupId,
            @NonNull UUID actorUserId
    ) {
        User actor = authorizationService.requireActor(actorUserId);
        shiftRepository.lockShiftById(shiftId);
        requireAuthorizedManagedShift(shiftId, actor);
        if (shiftSignupRepository.lockByIdAndShiftIdForUpdate(signupId, shiftId).isEmpty()) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND);
        }
        ShiftSignup signup = shiftSignupRepository.findByIdAndShiftId(signupId, shiftId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND));
        ShiftSignup cancelled = cancelSignupRecord(
                signup,
                "Cannot remove a signup with status " + signup.status() + "."
        );
        return ShiftRosterEntryView.from(cancelled);
    }

    private ShiftSignup cancelLockedSignup(ShiftSignup signup) {
        if (signup.status() == SignupStatus.CANCELLED) {
            return signup;
        }
        if (signup.status() != SignupStatus.REGISTERED) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot cancel a signup with status " + signup.status() + "."
            );
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        Shift shift = signup.shift();
        ShiftSlot slot = signup.slot();
        if (shift.endTime() == null || !shift.endTime().isAfter(now)) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Cannot cancel a signup for a shift that has already ended."
            );
        }
        if (slot != null && (slot.endTime() == null || !slot.endTime().isAfter(now))) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Cannot cancel a signup for a shift slot that has already ended."
            );
        }
        return markSignupCancelled(signup, now);
    }

    private ShiftSignup cancelSignupRecord(ShiftSignup signup, String conflictMessage) {
        if (signup.status() == SignupStatus.CANCELLED) {
            return signup;
        }
        if (signup.status() != SignupStatus.REGISTERED) {
            throw new HttpStatusException(HttpStatus.CONFLICT, conflictMessage);
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        return markSignupCancelled(signup, now);
    }

    private ShiftSignup markSignupCancelled(ShiftSignup signup, OffsetDateTime cancelledAt) {
        shiftSignupRepository.markCancelled(signup.id(), cancelledAt);
        ShiftSignup cancelled = signup.withStatus(SignupStatus.CANCELLED, cancelledAt);
        if (cancelled.user() == null || !cancelled.user().isDeleted()) {
            notificationService.queueBookingCancellation(cancelled);
        }
        return cancelled;
    }

    private Shift requireAuthorizedManagedShift(UUID shiftId, User actor) {
        Shift shift = shiftRepository.findById(shiftId).orElse(null);
        Project project = shift != null ? shift.project() : null;
        if (project == null) {
            if (!actor.role().hasPermission(Permission.SYSTEM_ADMIN)) {
                throw new HttpStatusException(
                        HttpStatus.FORBIDDEN,
                        "Forbidden: You do not have permission to manage shifts for this project"
                );
            }
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SHIFT_NOT_FOUND);
        }
        authorizationService.authorizeShiftManagement(actor, project);
        if (project.deletedAt() != null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SHIFT_NOT_FOUND);
        }
        return shift;
    }

    @Override
    @Transactional
    @NonNull
    public ClaimSignupsResult claimGuestSignups(@NonNull UUID actorUserId) {
        User user = authorizationService.requireActor(actorUserId);
        String email = Text.normalize(user.email());
        if (email == null) {
            return new ClaimSignupsResult(0, 0, List.of());
        }
        notificationService.acquireEmailResendLock(email);
        List<UUID> shiftIds = shiftSignupRepository.findUnclaimedShiftIdsByGuestEmail(email);
        if (shiftIds.isEmpty()) {
            return new ClaimSignupsResult(0, 0, List.of());
        }
        List<UUID> lockedShiftIds = shiftRepository.lockShiftsByIds(shiftIds);
        if (lockedShiftIds.isEmpty()) {
            return new ClaimSignupsResult(0, 0, List.of());
        }
        List<UUID> lockedSignupIds = shiftSignupRepository.lockUnclaimedByGuestEmailAndShiftIdsForUpdate(
                email,
                lockedShiftIds
        );
        if (lockedSignupIds.isEmpty()) {
            return new ClaimSignupsResult(0, 0, List.of());
        }
        List<ShiftSignup> unclaimed = shiftSignupRepository.findByIdInOrderByCreatedAtAscAndIdAsc(lockedSignupIds);
        List<ShiftSignupView> claimed = new ArrayList<>();
        List<UUID> claimedSignupIds = new ArrayList<>();
        int skippedConflicts = 0;
        for (ShiftSignup signup : unclaimed) {
            if (hasActiveClaimConflict(signup, user.id())) {
                skippedConflicts++;
                continue;
            }
            shiftSignupRepository.claimForUser(signup.id(), user.id());
            claimedSignupIds.add(signup.id());
            claimed.add(ShiftSignupView.from(signup.claimedBy(user)));
        }
        signupResendService.deleteRecoveryTokens(claimedSignupIds);
        return new ClaimSignupsResult(claimed.size(), skippedConflicts, claimed);
    }

    @Override
    @NonNull
    public ResendManagementLinkResponse resendManagementLink(
            @NonNull UUID shiftId,
            @NonNull ResendManagementLinkRequest request
    ) {
        return signupResendService.resendManagementLink(shiftId, request);
    }

    private boolean hasActiveClaimConflict(ShiftSignup signup, UUID userId) {
        if (signup.status() != SignupStatus.REGISTERED && signup.status() != SignupStatus.ATTENDED) {
            return false;
        }
        UUID shiftId = signup.shift().id();
        return signup.slot() == null
                ? shiftSignupRepository.existsActiveShiftSignupForUser(shiftId, userId)
                : shiftSignupRepository.existsActiveSlotSignupForUser(shiftId, signup.slot().id(), userId);
    }

    private String requireTokenHash(@Nullable String token) {
        String normalized = Text.normalize(token);
        if (normalized == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Management token is required.");
        }
        if (normalized.length() > MAX_MANAGEMENT_TOKEN_LENGTH) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Management token must be at most " + MAX_MANAGEMENT_TOKEN_LENGTH + " characters."
            );
        }
        return managementTokenService.hashToken(normalized);
    }

    private ShiftSignup loadManagedSignup(String tokenHash) {
        UUID signupId = shiftSignupRepository.findActiveSignupIdByTokenHash(tokenHash)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND));
        return loadVisibleManagedSignup(signupId);
    }

    private ShiftSignup loadVisibleManagedSignup(UUID signupId) {
        ShiftSignup signup = shiftSignupRepository.findById(signupId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND));
        Shift shift = signup.shift();
        Project project = shift != null ? shift.project() : null;
        if (project == null || !authorizationService.canViewProject(null, project)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SIGNUP_NOT_FOUND);
        }
        return signup;
    }

    @Nullable
    private String normalizeIdempotencyKey(@Nullable String idempotencyKey) {
        String normalized = Text.normalize(idempotencyKey);
        if (normalized != null && normalized.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Idempotency-Key must be at most " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters."
            );
        }
        return normalized;
    }

    @Nullable
    private User resolveAndValidateCaller(@Nullable UUID actorUserId, CreateShiftSignupRequest request) {
        if (actorUserId != null) {
            User actor = authorizationService.requireActor(actorUserId);
            if (request.guestName() != null || request.guestEmail() != null) {
                throw new HttpStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Authenticated users cannot supply guest details."
                );
            }
            return actor;
        }
        if (request.guestName() == null || request.guestEmail() == null) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Guest name and guest email are required."
            );
        }
        return null;
    }

    @Nullable
    private ShiftSlot lockAndLoadSlot(UUID shiftId, @Nullable UUID slotId) {
        if (slotId == null) {
            return null;
        }
        if (shiftSlotRepository.lockByIdAndShiftIdForUpdate(slotId, shiftId).isEmpty()) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SLOT_NOT_FOUND);
        }
        return shiftSlotRepository.findByIdAndShiftId(slotId, shiftId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, SLOT_NOT_FOUND));
    }

    private void validateShiftEligibility(@Nullable UUID actorUserId, Project project, Shift shift) {
        if (!authorizationService.canViewProject(actorUserId, project)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, SHIFT_NOT_FOUND);
        }
        if (project.status() != ProjectStatus.ACTIVE || !AuthorizationService.isPubliclyVisible(project.organization())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Project is not open for public signups.");
        }
        if (shift.endTime() == null || !shift.endTime().isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Cannot sign up for a shift that has already ended.");
        }
    }

    private BookingResult handleIdempotencyReplay(
            ShiftSignup existing,
            @Nullable User actor,
            CreateShiftSignupRequest request
    ) {
        boolean callerMatches = actor != null
                ? existing.user() != null && Objects.equals(existing.user().id(), actor.id())
                : existing.user() == null
                        && Objects.equals(existing.guestEmail(), request.guestEmail())
                        && Objects.equals(existing.guestName(), request.guestName());
        UUID existingSlotId = existing.slot() != null ? existing.slot().id() : null;
        boolean payloadMatches = Objects.equals(existingSlotId, request.slotId())
                && Objects.equals(existing.groupSize(), request.groupSize());
        if (!callerMatches || !payloadMatches) {
            throw new HttpStatusException(
                    HttpStatus.CONFLICT,
                    "Idempotency-Key was already used with a different signup request."
            );
        }
        return new BookingResult(ShiftSignupView.from(existing), true);
    }

    private int validateGroupSize(Project project, @Nullable Integer rawGroupSize) {
        int groupSize = rawGroupSize != null ? rawGroupSize : 1;
        if (groupSize < 1) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Group size must be at least 1.");
        }
        if (project.maxGroupSize() != null && groupSize > project.maxGroupSize()) {
            throw new HttpStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Group size exceeds the project maximum of " + project.maxGroupSize() + "."
            );
        }
        return groupSize;
    }

    private void ensureNoDuplicateSignup(
            UUID shiftId,
            @Nullable ShiftSlot slot,
            @Nullable User actor,
            CreateShiftSignupRequest request
    ) {
        if (hasActiveSignup(shiftId, slot, actor, request.guestEmail())) {
            String message = slot == null
                    ? "An active signup already exists for this shift."
                    : "An active signup already exists for this shift slot.";
            throw new HttpStatusException(HttpStatus.CONFLICT, message);
        }
    }

    private boolean hasActiveSignup(
            UUID shiftId,
            @Nullable ShiftSlot slot,
            @Nullable User actor,
            @Nullable String guestEmail
    ) {
        if (actor != null) {
            return slot == null
                    ? shiftSignupRepository.existsActiveShiftSignupForUser(shiftId, actor.id())
                    : shiftSignupRepository.existsActiveSlotSignupForUser(shiftId, slot.id(), actor.id());
        }
        if (guestEmail == null) {
            return false;
        }
        return slot == null
                ? shiftSignupRepository.existsActiveShiftSignupForGuest(shiftId, guestEmail)
                : shiftSignupRepository.existsActiveSlotSignupForGuest(shiftId, slot.id(), guestEmail);
    }

    private void ensureCapacityAvailable(Shift shift, @Nullable ShiftSlot slot, int groupSize) {
        if (shift.capacity() != null) {
            long bookedShiftSpots = shiftSignupRepository.sumActiveGroupSizeByShiftId(shift.id());
            if (bookedShiftSpots + groupSize > shift.capacity()) {
                throw new HttpStatusException(HttpStatus.CONFLICT, "Shift does not have enough remaining spots.");
            }
        }
        if (slot != null && slot.capacity() != null) {
            long bookedSlotSpots = shiftSignupRepository.sumActiveGroupSizeBySlotId(slot.id());
            if (bookedSlotSpots + groupSize > slot.capacity()) {
                throw new HttpStatusException(HttpStatus.CONFLICT, "Shift slot does not have enough remaining spots.");
            }
        }
    }
}
