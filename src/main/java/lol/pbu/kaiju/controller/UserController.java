package lol.pbu.kaiju.controller;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import jakarta.validation.Valid;
import lol.pbu.kaiju.domain.User;
import lol.pbu.kaiju.dto.CreateUserRequest;
import lol.pbu.kaiju.dto.UpdateUserRequest;
import lol.pbu.kaiju.model.ClaimSignupsResult;
import lol.pbu.kaiju.model.UserRole;
import lol.pbu.kaiju.security.ClaimExtractor;
import lol.pbu.kaiju.service.SignupService;
import lol.pbu.kaiju.service.UserService;
import lol.pbu.kaiju.util.PageRequests;

import java.security.Principal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;
import static lol.pbu.kaiju.security.Permission.SYSTEM_ADMIN_CLAIM;
import static lol.pbu.kaiju.security.Permission.SYSTEM_USER_MANAGE_CLAIM;

@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/users")
public class UserController {

    public static final String DEFAULT_SORT_FIELD = "email";

    private final UserService userService;
    private final SignupService signupService;

    public UserController(UserService userService, SignupService signupService) {
        this.userService = userService;
        this.signupService = signupService;
    }

    @Get("/me")
    public User getCurrentUser(Principal principal) {
        UUID userId = UUID.fromString(principal.getName());
        return userService.getCurrentUser(userId);
    }

    /**
     * Links any unclaimed guest signups with the signed-in user's verified email to their account.
     * Skips active guest signups that conflict with an existing active signup on the same shift or slot.
     * Throws 403 FORBIDDEN if the caller's email is not verified.
     *
     * @param authentication the authenticated user details and claims
     * @return counts of claimed and skipped signups along with the claimed signup views
     */
    @Post("/me/claim-signups")
    public ClaimSignupsResult claimSignups(Authentication authentication) {
        if (!ClaimExtractor.isEmailVerified(authentication.getAttributes().get("email_verified"))) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, "Verified email is required to claim guest signups.");
        }
        UUID userId = UUID.fromString(authentication.getName());
        return signupService.claimGuestSignups(userId);
    }

    @Get
    @Secured(SYSTEM_USER_MANAGE_CLAIM)
    public CursoredPage<User> getUsers(@Nullable @Valid CursoredPageable pageable) {
        return userService.getUsers(PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD));
    }

    @Get("/{id}")
    public Optional<User> getUser(@PathVariable UUID id, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        return userService.getUserById(id, actorUserId);
    }

    @Secured(SYSTEM_USER_MANAGE_CLAIM)
    @Post
    public User addUser(@Valid @Body CreateUserRequest request, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        UserRole targetRole = request.role() != null ? request.role() : UserRole.STANDARD_USER;
        User safeUser = User.forCreation(
                request.email(),
                targetRole,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        return userService.createUser(safeUser, actorUserId);
    }

    /**
     * Updates an existing user by ID.
     * Keeps the existing user's role and createdAt timestamp unchanged.
     * Only a user manager or system admin can update an account.
     * Throws 403 FORBIDDEN if the caller lacks user management permission.
     * Throws 404 NOT_FOUND if the user does not exist or is deleted.
     * Throws 409 CONFLICT if the account is externally managed or the email is already in use.
     *
     * @param id        the ID of the user to update
     * @param request   the updated user details
     * @param principal the authenticated principal
     * @return the updated user
     */
    @Secured({SYSTEM_USER_MANAGE_CLAIM, SYSTEM_ADMIN_CLAIM})
    @Put("/{id}")
    public User updateUser(@PathVariable UUID id, @Valid @Body UpdateUserRequest request, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        User candidate = User.forEmailUpdate(id, request.email());
        return userService.updateUser(id, candidate, actorUserId);
    }

    /**
     * Deletes a user by ID after checking that it exists.
     * Only the user themselves or a user manager can delete an account.
     * Throws 403 FORBIDDEN if the caller tries to delete another account without user management permission.
     * Throws 404 NOT_FOUND if the user does not exist.
     *
     * @param id        the ID of the user to delete
     * @param principal the authenticated principal
     */
    @Delete("/{id}")
    public void deleteUser(@PathVariable UUID id, Principal principal) {
        UUID actorUserId = UUID.fromString(principal.getName());
        userService.deleteUser(id, actorUserId);
    }
}
