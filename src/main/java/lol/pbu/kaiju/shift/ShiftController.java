package lol.pbu.kaiju.shift;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.annotation.Status;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import jakarta.validation.Valid;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.signup.BookingResult;
import lol.pbu.kaiju.signup.CreateShiftSignupRequest;
import lol.pbu.kaiju.signup.ResendManagementLinkRequest;
import lol.pbu.kaiju.signup.ResendManagementLinkResponse;
import lol.pbu.kaiju.signup.ShiftRosterEntryView;
import lol.pbu.kaiju.signup.ShiftSignupView;
import lol.pbu.kaiju.signup.SignupService;
import lol.pbu.kaiju.signup.SignupStatus;
import lol.pbu.kaiju.tag.Tag;

import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_ANONYMOUS;
import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;

@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/shifts")
public class ShiftController {

    public static final String DEFAULT_SORT_FIELD = "id";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "id", "isVirtual", "startTime", "endTime", "capacity"
    );

    private final ShiftService shiftService;
    private final SignupService signupService;
    private final AuthorizationService authorizationService;

    public ShiftController(
            ShiftService shiftService,
            SignupService signupService,
            AuthorizationService authorizationService
    ) {
        this.shiftService = shiftService;
        this.signupService = signupService;
        this.authorizationService = authorizationService;
    }

    @Secured(IS_ANONYMOUS)
    @Get
    public CursoredPage<ShiftView> getShifts(
            @Nullable @QueryValue UUID projectId,
            @Nullable @Valid CursoredPageable pageable,
            @Nullable Principal principal
    ) {
        CursoredPageable resolved = PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS);
        UUID userId = principal != null ? UUID.fromString(principal.getName()) : null;
        if (authorizationService.isSystemAdmin(userId)) {
            return shiftService.getShiftViews(projectId, resolved);
        }
        return shiftService.getActiveShiftViews(projectId, resolved);
    }

    @Secured(IS_ANONYMOUS)
    @Get("/{id}")
    public Optional<ShiftView> getShift(@PathVariable UUID id, @Nullable Principal principal) {
        return findAuthorizedShift(id, principal).map(shiftService::toShiftView);
    }

    /**
     * Lists volunteer and guest signups for a shift, optionally filtered by status.
     * Allows system admins, organization managers or admins, regional admins with jurisdiction, and project sponsors.
     * Throws 401 UNAUTHORIZED if the caller is not signed in.
     * Throws 403 FORBIDDEN if the caller cannot manage shifts for the project.
     * Throws 404 NOT_FOUND if the shift does not exist or belongs to a soft-deleted project.
     *
     * @param id        the shift ID
     * @param status    optional signup status filter
     * @param principal the signed-in caller
     * @return the matching roster entries in signup order
     */
    @Get("/{id}/signups")
    public List<ShiftRosterEntryView> getShiftSignups(
            @PathVariable UUID id,
            @Nullable @QueryValue SignupStatus status,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return signupService.getShiftRoster(id, status, actorUserId);
    }

    /**
     * Removes a volunteer or guest signup from a shift by marking it cancelled and freeing its booked spots.
     * Calling this again on an already cancelled signup returns the cancelled entry without error.
     * Allows system admins, organization managers or admins, regional admins with jurisdiction, and project sponsors.
     * Throws 401 UNAUTHORIZED if the caller is not signed in.
     * Throws 403 FORBIDDEN if the caller cannot manage shifts for the project.
     * Throws 404 NOT_FOUND if the shift or signup does not exist.
     * Throws 409 CONFLICT if the signup status cannot be cancelled.
     *
     * @param id        the shift ID
     * @param signupId  the signup ID to remove
     * @param principal the signed-in caller
     * @return the updated roster entry
     */
    @Delete("/{id}/signups/{signupId}")
    public ShiftRosterEntryView removeShiftSignup(
            @PathVariable UUID id,
            @PathVariable UUID signupId,
            Principal principal
    ) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return signupService.removeShiftSignup(id, signupId, actorUserId);
    }

    /**
     * Signs up a signed-in volunteer or guest for a shift or one of its time slots.
     * Returns 201 CREATED for a new signup, or 200 OK when retrying with the same Idempotency-Key and request.
     * Throws 400 BAD_REQUEST if the input is invalid, the project is not open, or the shift or slot has ended.
     * Throws 401 UNAUTHORIZED if the signed-in user account cannot be found.
     * Throws 404 NOT_FOUND if the shift or slot does not exist or is hidden from the caller.
     * Throws 409 CONFLICT if an active signup already exists, spots are full, or the Idempotency-Key was used for a different request.
     *
     * @param id             the shift ID
     * @param request        the signup details
     * @param principal      the signed-in caller, or null for guests
     * @param idempotencyKey optional key to safely retry the same signup
     * @return the created or matching signup
     */
    @Secured(IS_ANONYMOUS)
    @Post("/{id}/signups")
    public HttpResponse<ShiftSignupView> createSignup(
            @PathVariable UUID id,
            @Valid @Body CreateShiftSignupRequest request,
            @Nullable Principal principal,
            @Nullable @Header("Idempotency-Key") String idempotencyKey
    ) {
        UUID actorUserId = principal != null ? UUID.fromString(principal.getName()) : null;
        BookingResult result = signupService.createSignup(id, request, actorUserId, idempotencyKey);
        return result.replayed() ? HttpResponse.ok(result.signup()) : HttpResponse.created(result.signup());
    }

    /**
     * Requests a new private management link email for active guest signups on a shift.
     * Always returns 202 ACCEPTED with the same message when notifications are enabled so callers cannot tell whether an email has a signup.
     * Throws 400 BAD_REQUEST if the email address is missing or invalid.
     * Throws 503 SERVICE_UNAVAILABLE if email notifications are disabled.
     *
     * @param id      the shift ID
     * @param request the guest email address
     * @return a generic confirmation message
     */
    @Secured(IS_ANONYMOUS)
    @Status(HttpStatus.ACCEPTED)
    @Post("/{id}/signups/resend-link")
    public HttpResponse<ResendManagementLinkResponse> resendManagementLink(
            @PathVariable UUID id,
            @Valid @Body ResendManagementLinkRequest request
    ) {
        return HttpResponse.accepted().body(signupService.resendManagementLink(id, request));
    }

    /**
     * Lists the time slots for a shift in start-time order.
     * Matches the same viewing rules as the shift itself.
     * Throws 403 FORBIDDEN if a signed-in caller cannot view the shift.
     * Throws 404 NOT_FOUND if the shift does not exist or is hidden from the caller.
     *
     * @param id        the shift ID
     * @param principal the signed-in caller, or null for guests
     * @return the ordered list of slots for the shift
     */
    @Secured(IS_ANONYMOUS)
    @Get("/{id}/slots")
    public List<ShiftSlotView> getShiftSlots(@PathVariable UUID id, @Nullable Principal principal) {
        Shift shift = findAuthorizedShift(id, principal)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        return shiftService.getShiftSlots(shift.id());
    }

    /**
     * Adds a new time slot inside a shift on a draft, pending, or active project.
     * Allows system admins, organization managers or admins, regional admins with jurisdiction, and project sponsors.
     * Throws 400 BAD_REQUEST if the slot times or capacity are invalid or the project is not DRAFT, PENDING, or ACTIVE.
     * Throws 403 FORBIDDEN if the caller cannot manage shifts for the project.
     * Throws 404 NOT_FOUND if the shift does not exist.
     *
     * @param id        the shift ID
     * @param request   the new slot details
     * @param principal the signed-in caller
     * @return the created slot with its open spot count
     */
    @Post("/{id}/slots")
    public ShiftSlotView addShiftSlot(
            @PathVariable UUID id,
            @Valid @Body CreateShiftSlotRequest request,
            Principal principal
    ) {
        ShiftSlot slot = ShiftSlot.forCreation(
                request.title(),
                request.startTime(),
                request.endTime(),
                request.capacity(),
                request.contributionType()
        );
        UUID actorUserId = UUID.fromString(principal.getName());
        return shiftService.createShiftSlot(id, slot, actorUserId);
    }

    /**
     * Updates an existing time slot on a shift.
     * Allows system admins, organization managers or admins, regional admins with jurisdiction, and project sponsors.
     * Throws 400 BAD_REQUEST if the slot times or capacity are invalid or the project is not DRAFT, PENDING, or ACTIVE.
     * Throws 403 FORBIDDEN if the caller cannot manage shifts for the project.
     * Throws 404 NOT_FOUND if the shift or slot does not exist.
     * Throws 409 CONFLICT if the new capacity is lower than active booked spots.
     *
     * @param id        the shift ID
     * @param slotId    the slot ID to update
     * @param request   the updated slot details
     * @param principal the signed-in caller
     * @return the updated slot with its current open spot count
     */
    @Put("/{id}/slots/{slotId}")
    public ShiftSlotView updateShiftSlot(
            @PathVariable UUID id,
            @PathVariable UUID slotId,
            @Valid @Body UpdateShiftSlotRequest request,
            Principal principal
    ) {
        ShiftSlot slot = ShiftSlot.forCreation(
                request.title(),
                request.startTime(),
                request.endTime(),
                request.capacity(),
                request.contributionType()
        );
        UUID actorUserId = UUID.fromString(principal.getName());
        return shiftService.updateShiftSlot(id, slotId, slot, actorUserId);
    }

    /**
     * Deletes a time slot from a shift when it has no active volunteer signups.
     * Allows system admins, organization managers or admins, regional admins with jurisdiction, and project sponsors.
     * Throws 400 BAD_REQUEST if the project is not DRAFT, PENDING, or ACTIVE.
     * Throws 403 FORBIDDEN if the caller cannot manage shifts for the project.
     * Throws 404 NOT_FOUND if the shift or slot does not exist.
     * Throws 409 CONFLICT if volunteers are currently signed up for the slot.
     *
     * @param id        the shift ID
     * @param slotId    the slot ID to delete
     * @param principal the signed-in caller
     */
    @Delete("/{id}/slots/{slotId}")
    public void deleteShiftSlot(@PathVariable UUID id, @PathVariable UUID slotId, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        shiftService.deleteShiftSlot(id, slotId, actorUserId);
    }

    private Optional<Shift> findAuthorizedShift(UUID id, @Nullable Principal principal) {
        UUID userId = principal != null ? UUID.fromString(principal.getName()) : null;
        return shiftService.getShiftById(id)
                .filter(shift -> userId != null || authorizationService.canViewShift(null, shift))
                .map(shift -> {
                    if (userId != null) {
                        authorizationService.authorizeShiftView(userId, shift);
                    }
                    return shift;
                });
    }

    @Post
    public Shift addShift(@Valid @Body CreateShiftRequest request, Principal principal) {
        Shift shift = Shift.forSubmission(
                null,
                stubProject(request.projectId()),
                request.isVirtual(),
                stubLocation(request.locationId()),
                request.startTime(),
                request.endTime(),
                request.capacity(),
                request.timezone(),
                stubTags(request.tagIds())
        );
        UUID actorUserId = UUID.fromString(principal.getName());
        return shiftService.createShift(shift, actorUserId);
    }

    /**
     * Updates an existing shift by its ID after validating that it exists.
     * Allows system admins, organization managers or admins, regional admins with jurisdiction, and project sponsors.
     * Throws 400 BAD_REQUEST if the project is not DRAFT, PENDING, or ACTIVE, the shift times, location, or timezone are invalid, or existing appointment slots fall outside the updated time window.
     * Throws 403 FORBIDDEN if the caller is not allowed to manage shifts for the project.
     * Throws 404 NOT_FOUND if the shift does not exist.
     * Throws 409 CONFLICT if the new capacity is lower than active booked spots.
     *
     * @param id        the ID of the shift to update
     * @param request   the updated shift details
     * @param principal the authenticated principal
     * @return the updated shift
     */
    @Put("/{id}")
    public Shift updateShift(@PathVariable UUID id, @Valid @Body UpdateShiftRequest request, Principal principal) {
        Shift candidate = Shift.forSubmission(
                id,
                null,
                request.isVirtual(),
                stubLocation(request.locationId()),
                request.startTime(),
                request.endTime(),
                request.capacity(),
                request.timezone(),
                stubTags(request.tagIds())
        );
        UUID actorUserId = UUID.fromString(principal.getName());
        return shiftService.updateShift(id, candidate, actorUserId);
    }

    /**
     * Deletes a shift by its ID after validating that it exists.
     * Allows system admins, organization managers or admins, regional admins with jurisdiction, and project sponsors.
     * Throws 403 FORBIDDEN if the caller is not allowed to manage shifts for the project.
     * Throws 404 NOT_FOUND if the shift does not exist.
     *
     * @param id        the ID of the shift to delete
     * @param principal the authenticated principal
     */
    @Delete("/{id}")
    public void deleteShift(@PathVariable UUID id, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        shiftService.deleteShift(id, actorUserId);
    }

    private Project stubProject(UUID projectId) {
        return Project.forId(projectId);
    }

    private Location stubLocation(@Nullable UUID locationId) {
        if (locationId == null) {
            return null;
        }
        return Location.forId(locationId);
    }

    private List<Tag> stubTags(@Nullable List<UUID> tagIds) {
        if (tagIds == null || tagIds.isEmpty()) {
            return List.of();
        }
        return tagIds.stream()
                .map(Tag::forId)
                .toList();
    }
}
