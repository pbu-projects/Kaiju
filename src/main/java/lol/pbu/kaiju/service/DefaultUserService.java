package lol.pbu.kaiju.service;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.domain.User;
import lol.pbu.kaiju.model.UserRole;
import lol.pbu.kaiju.repository.UserRepository;
import lol.pbu.kaiju.security.AuthorizationService;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.postgresql.util.PSQLState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Singleton
public class DefaultUserService implements UserService {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultUserService.class);
    private static final String SQL_STATE_UNIQUE_VIOLATION = PSQLState.UNIQUE_VIOLATION.getState();
    private static final String USER_NOT_FOUND = "User not found";
    private static final String USER_ACCOUNT_DELETED = "User account is deleted";
    private static final String EMAIL_ALREADY_IN_USE = "Email already in use";
    private static final int MAX_ISSUER_LENGTH = 512;
    private static final int MAX_SUBJECT_LENGTH = 255;
    private static final int MAX_EMAIL_LENGTH = 255;

    private final UserRepository userRepository;
    private final AuthorizationService authorizationService;

    public DefaultUserService(UserRepository userRepository, AuthorizationService authorizationService) {
        this.userRepository = userRepository;
        this.authorizationService = authorizationService;
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public CursoredPage<User> getUsers(@NonNull CursoredPageable pageable) {
        return userRepository.findByDeletedAtIsNull(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public User getCurrentUser(@NonNull UUID actorUserId) {
        return findActiveUserById(actorUserId)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, USER_NOT_FOUND));
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<User> getUserById(@NonNull UUID id, @NonNull UUID actorUserId) {
        authorizationService.authorizeSelfOrUserManager(actorUserId, id);
        return findActiveUserById(id);
    }

    @Override
    @Transactional(readOnly = true)
    @NonNull
    public Optional<User> getUserByEmail(@Nullable String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        return userRepository.findByEmailAndDeletedAtIsNull(canonicalizeEmail(email));
    }

    @Override
    @Transactional
    @NonNull
    public User createUser(@NonNull User user, @NonNull UUID actorUserId) {
        authorizationService.authorizeUserManager(actorUserId);
        String canonicalEmail = user.email() != null ? canonicalizeEmail(user.email()) : null;
        User toSave = user.withCreationDetails(
                canonicalEmail,
                UserRole.STANDARD_USER,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        try {
            return userRepository.save(toSave);
        } catch (Exception ex) {
            if (isUniqueConstraintViolation(ex)) {
                throw new HttpStatusException(HttpStatus.CONFLICT, EMAIL_ALREADY_IN_USE);
            }
            throw ex;
        }
    }

    @Override
    @Transactional
    @NonNull
    public User updateUser(@NonNull UUID id, @NonNull User user, @NonNull UUID actorUserId) {
        authorizationService.authorizeUserManager(actorUserId);
        String canonicalEmail = user.email() != null ? canonicalizeEmail(user.email()) : null;
        long updatedRows;
        try {
            updatedRows = userRepository.updateUnboundEmailIfActive(id, canonicalEmail);
        } catch (Exception ex) {
            if (isUniqueConstraintViolation(ex)) {
                throw new HttpStatusException(HttpStatus.CONFLICT, EMAIL_ALREADY_IN_USE);
            }
            throw ex;
        }
        if (updatedRows == 0) {
            User reloaded = findActiveUserById(id)
                    .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, USER_NOT_FOUND));
            if (reloaded.issuer() != null || reloaded.subject() != null) {
                throw new HttpStatusException(HttpStatus.CONFLICT, "Cannot change email for externally managed account");
            }
            throw new HttpStatusException(HttpStatus.NOT_FOUND, USER_NOT_FOUND);
        }
        return findActiveUserById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, USER_NOT_FOUND));
    }

    @Override
    @Transactional
    @NonNull
    public User updateRole(@NonNull UUID id, @NonNull UserRole role, @NonNull UUID actorUserId) {
        authorizationService.authorizeSystemAdmin(actorUserId);
        long updated = userRepository.updateRole(id, role);
        if (updated == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, USER_NOT_FOUND);
        }
        return findActiveUserById(id)
                .orElseThrow(() -> new HttpStatusException(HttpStatus.NOT_FOUND, USER_NOT_FOUND));
    }

    @Override
    @Transactional
    public void deleteUser(@NonNull UUID id, @NonNull UUID actorUserId) {
        authorizationService.authorizeSelfOrUserManager(actorUserId, id);
        long count = userRepository.softDeleteById(id, OffsetDateTime.now(ZoneOffset.UTC));
        if (count == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, USER_NOT_FOUND);
        }
        userRepository.deleteOrganizationUsersByUserId(id);
        userRepository.deleteRegionUsersByUserId(id);
        userRepository.deleteProjectUsersByUserId(id);
        userRepository.deleteSavedProjectsByUserId(id);
        userRepository.cancelActiveShiftSignupsByUserId(id);
    }

    // Kept non-transactional so a PostgreSQL SQLState 23505 race never aborts a surrounding transaction (25P02).
    @Override
    @NonNull
    public User provisionOrGetUser(
            @NonNull String issuer,
            @NonNull String subject,
            @NonNull String email,
            @NonNull UserRole initialRole
    ) {
        String canonicalIssuer = requireValidClaim(issuer, MAX_ISSUER_LENGTH, "Issuer");
        String canonicalSubject = requireValidClaim(subject, MAX_SUBJECT_LENGTH, "Subject");
        String canonicalEmail = requireValidEmail(email);

        Optional<User> byIdentity = userRepository.findByIssuerAndSubject(canonicalIssuer, canonicalSubject);
        if (byIdentity.isPresent()) {
            return syncMatchedIdentityUser(byIdentity.get(), canonicalEmail);
        }

        Optional<User> byEmail = userRepository.findByEmail(canonicalEmail);
        if (byEmail.isPresent()) {
            return bindOrRejectExistingEmailUser(byEmail.get(), canonicalIssuer, canonicalSubject);
        }

        User newUser = User.forProvisioning(
                canonicalIssuer,
                canonicalSubject,
                canonicalEmail,
                defaultRoleIfNull(initialRole),
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        try {
            return userRepository.save(newUser);
        } catch (Exception ex) {
            if (!isUniqueConstraintViolation(ex)) {
                LOG.error("Database error occurred during user provisioning for email: {}", canonicalEmail, ex);
                throw wrapDatabaseError("Database error during user provisioning", ex);
            }
            LOG.info("Concurrent user insertion detected for email: {}. Resolving existing record.", canonicalEmail);
            return resolveUniqueViolation(canonicalIssuer, canonicalSubject, canonicalEmail, ex);
        }
    }

    private Optional<User> findActiveUserById(UUID id) {
        return userRepository.findById(id).filter(user -> !user.isDeleted());
    }

    private User syncMatchedIdentityUser(User existing, String canonicalEmail) {
        if (existing.isDeleted()) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, USER_ACCOUNT_DELETED);
        }
        if (canonicalEmail.equals(existing.email())) {
            return existing;
        }
        try {
            long updatedRows = userRepository.updateEmailIfActive(existing.id(), canonicalEmail);
            if (updatedRows == 0) {
                throw new HttpStatusException(HttpStatus.UNAUTHORIZED, USER_ACCOUNT_DELETED);
            }
            return existing.withEmail(canonicalEmail);
        } catch (Exception ex) {
            if (isUniqueConstraintViolation(ex)) {
                throw new HttpStatusException(HttpStatus.UNAUTHORIZED, EMAIL_ALREADY_IN_USE);
            }
            throw wrapDatabaseError("Database error during user email sync", ex);
        }
    }

    private User bindOrRejectExistingEmailUser(User existing, String canonicalIssuer, String canonicalSubject) {
        if (existing.isDeleted()) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, USER_ACCOUNT_DELETED);
        }
        if (canonicalIssuer.equals(existing.issuer()) && canonicalSubject.equals(existing.subject())) {
            return existing;
        }
        if (existing.issuer() != null || existing.subject() != null) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "User account is already bound to another identity");
        }
        try {
            long updatedRows = userRepository.bindIdentity(existing.id(), existing.email(), canonicalIssuer, canonicalSubject);
            if (updatedRows > 0) {
                return existing.withIdentity(canonicalIssuer, canonicalSubject);
            }
        } catch (Exception ex) {
            if (isUniqueConstraintViolation(ex)) {
                throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "Identity is already bound to another account");
            }
            throw wrapDatabaseError("Database error during user identity binding", ex);
        }
        User reloaded = userRepository.findById(existing.id())
                .orElseThrow(() -> new HttpStatusException(HttpStatus.UNAUTHORIZED, "User account could not be bound"));
        if (reloaded.isDeleted()
                || !canonicalIssuer.equals(reloaded.issuer())
                || !canonicalSubject.equals(reloaded.subject())) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "User account could not be bound");
        }
        return reloaded;
    }

    private User resolveUniqueViolation(
            String canonicalIssuer,
            String canonicalSubject,
            String canonicalEmail,
            Exception cause
    ) {
        Optional<User> byIdentity = userRepository.findByIssuerAndSubject(canonicalIssuer, canonicalSubject);
        if (byIdentity.isPresent()) {
            return syncMatchedIdentityUser(byIdentity.get(), canonicalEmail);
        }
        Optional<User> byEmail = userRepository.findByEmail(canonicalEmail);
        if (byEmail.isPresent()) {
            return bindOrRejectExistingEmailUser(byEmail.get(), canonicalIssuer, canonicalSubject);
        }
        throw new IllegalStateException("User record could not be found after unique violation on email: " + canonicalEmail, cause);
    }

    private String requireValidEmail(@Nullable String email) {
        if (email == null) {
            return requireValidClaim(null, MAX_EMAIL_LENGTH, "Email");
        }
        return requireValidClaim(canonicalizeEmail(email), MAX_EMAIL_LENGTH, "Email");
    }

    private UserRole defaultRoleIfNull(@Nullable UserRole initialRole) {
        return initialRole != null ? initialRole : UserRole.STANDARD_USER;
    }

    private String requireValidClaim(@Nullable String value, int maxLength, String fieldName) {
        if (value == null) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, fieldName + " must not be null");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, fieldName + " must not be blank");
        }
        if (trimmed.length() > maxLength) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, fieldName + " exceeds maximum length of " + maxLength);
        }
        return trimmed;
    }

    private RuntimeException wrapDatabaseError(String message, Exception ex) {
        if (ex instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new IllegalStateException(message, ex);
    }

    private String canonicalizeEmail(@NonNull String email) {
        return email.toLowerCase(Locale.ROOT).trim();
    }

    private boolean isUniqueConstraintViolation(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SQLException sqlException
                    && SQL_STATE_UNIQUE_VIOLATION.equals(sqlException.getSQLState())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
