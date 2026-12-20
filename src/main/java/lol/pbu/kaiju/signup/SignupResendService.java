package lol.pbu.kaiju.signup;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.notification.NotificationService;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.shift.Shift;
import lol.pbu.kaiju.shift.ShiftSlot;

import java.sql.Connection;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Singleton
class SignupResendService {

    private static final ResendManagementLinkResponse UNIFORM_RESPONSE = new ResendManagementLinkResponse(
            "If we found an active guest signup for that email on this shift, we sent a new management link."
    );

    private final SignupResendProperties properties;
    private final ShiftSignupRepository shiftSignupRepository;
    private final RecoveryTokenRepository recoveryTokenRepository;
    private final AuthorizationService authorizationService;
    private final ManagementTokenService managementTokenService;
    private final NotificationService notificationService;
    private final TransactionOperations<Connection> transactionOperations;

    SignupResendService(
            SignupResendProperties properties,
            ShiftSignupRepository shiftSignupRepository,
            RecoveryTokenRepository recoveryTokenRepository,
            AuthorizationService authorizationService,
            ManagementTokenService managementTokenService,
            NotificationService notificationService,
            TransactionOperations<Connection> transactionOperations
    ) {
        this.properties = properties;
        this.shiftSignupRepository = shiftSignupRepository;
        this.recoveryTokenRepository = recoveryTokenRepository;
        this.authorizationService = authorizationService;
        this.managementTokenService = managementTokenService;
        this.notificationService = notificationService;
        this.transactionOperations = transactionOperations;
    }

    ResendManagementLinkResponse resendManagementLink(UUID shiftId, ResendManagementLinkRequest request) {
        if (!notificationService.isEnabled()) {
            throw new HttpStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Email notifications are currently unavailable.");
        }
        String normalizedEmail = normalizeEmail(request.email());
        if (normalizedEmail == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Email is required.");
        }

        return transactionOperations.executeWrite(status -> {
            notificationService.acquireEmailResendLock(normalizedEmail);

            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
            List<ShiftSignup> eligibleSignups = loadEligibleSignups(shiftId, normalizedEmail, now);
            if (!eligibleSignups.isEmpty() && !isThrottled(shiftId, normalizedEmail, now)) {
                issueRecoveryTokens(eligibleSignups, now.plus(properties.recoveryTokenTtl()));
            }
            return UNIFORM_RESPONSE;
        });
    }

    int deleteRecoveryTokens(List<UUID> signupIds) {
        return recoveryTokenRepository.deleteBySignupIds(signupIds);
    }

    private List<ShiftSignup> loadEligibleSignups(UUID shiftId, String normalizedEmail, OffsetDateTime now) {
        if (shiftSignupRepository.lockShiftForKeyShare(shiftId).isEmpty()) {
            return List.of();
        }
        List<UUID> lockedIds = shiftSignupRepository.lockActiveGuestSignupsByShiftIdAndEmailForUpdate(
                shiftId,
                normalizedEmail
        );
        if (lockedIds.isEmpty()) {
            return List.of();
        }
        return shiftSignupRepository.findByIdInOrderByCreatedAtAscAndIdAsc(lockedIds).stream()
                .filter(signup -> isEligibleForResend(signup, now))
                .toList();
    }

    private void issueRecoveryTokens(List<ShiftSignup> eligibleSignups, OffsetDateTime expiresAt) {
        Map<UUID, String> rawTokensBySignupId = new LinkedHashMap<>();
        for (ShiftSignup signup : eligibleSignups) {
            String rawToken = managementTokenService.generateToken();
            String tokenHash = managementTokenService.hashToken(rawToken);
            if (recoveryTokenRepository.insertRecoveryToken(UUID.randomUUID(), signup.id(), tokenHash, expiresAt)) {
                rawTokensBySignupId.put(signup.id(), rawToken);
            }
        }
        if (rawTokensBySignupId.isEmpty()) {
            return;
        }
        List<ShiftSignup> tokenSignups = eligibleSignups.stream()
                .filter(signup -> rawTokensBySignupId.containsKey(signup.id()))
                .toList();
        notificationService.queueManagementLinkResend(tokenSignups, rawTokensBySignupId, expiresAt);
    }

    private boolean isEligibleForResend(ShiftSignup signup, OffsetDateTime now) {
        Shift shift = signup.shift();
        Project project = shift != null ? shift.project() : null;
        if (project == null || !authorizationService.canViewProject(null, project)) {
            return false;
        }
        if (shift.endTime() == null || !shift.endTime().isAfter(now)) {
            return false;
        }
        ShiftSlot slot = signup.slot();
        return slot == null || (slot.endTime() != null && slot.endTime().isAfter(now));
    }

    private boolean isThrottled(UUID shiftId, String normalizedEmail, OffsetDateTime now) {
        OffsetDateTime cooldownSince = now.minus(properties.cooldown());
        if (notificationService.existsRecentResendForShiftAndEmail(shiftId, normalizedEmail, cooldownSince)) {
            return true;
        }
        OffsetDateTime dailyCapSince = now.minusHours(24);
        return notificationService.countRecentResendsForEmail(normalizedEmail, dailyCapSince) >= properties.dailyCapPerEmail();
    }

    private static String normalizeEmail(String rawEmail) {
        String normalized = Text.normalize(rawEmail);
        return normalized != null ? normalized.toLowerCase(Locale.ROOT) : null;
    }
}
