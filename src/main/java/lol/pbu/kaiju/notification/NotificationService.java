package lol.pbu.kaiju.notification;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.TransactionOperations;
import io.micronaut.transaction.annotation.TransactionalEventListener;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.organization.VerificationStatus;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.region.AdministrativeRegion;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.shift.Shift;
import lol.pbu.kaiju.signup.ShiftSignup;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Singleton
public class NotificationService {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationService.class);
    private static final Duration BASE_BACKOFF = Duration.ofSeconds(30);
    private static final Duration MAX_BACKOFF = Duration.ofHours(1);
    private static final int MAX_ERROR_LENGTH = 1000;
    private static final int MAX_DEDUPE_KEY_LENGTH = 255;
    private static final String PROJECT_REQUIRED = "Project is required.";

    private final NotificationProperties properties;
    private final NotificationOutboxRepository outboxRepository;
    private final NotificationRecipientRepository recipientRepository;
    private final ShiftReminderRepository shiftReminderRepository;
    private final EmailTemplateRenderer templateRenderer;
    private final EmailSender emailSender;
    private final ApplicationEventPublisher<NotificationQueuedEvent> eventPublisher;
    private final TransactionOperations<Connection> transactionOperations;
    private final ExecutorService virtualExecutor;
    private final Semaphore sendSemaphore;

    public NotificationService(
            NotificationProperties properties,
            NotificationRepositories repositories,
            EmailTemplateRenderer templateRenderer,
            EmailSender emailSender,
            ApplicationEventPublisher<NotificationQueuedEvent> eventPublisher,
            TransactionOperations<Connection> transactionOperations,
            @Named(TaskExecutors.VIRTUAL) ExecutorService virtualExecutor
    ) {
        this.properties = properties;
        this.outboxRepository = repositories.outbox();
        this.recipientRepository = repositories.recipients();
        this.shiftReminderRepository = repositories.shiftReminders();
        this.templateRenderer = templateRenderer;
        this.emailSender = emailSender;
        this.eventPublisher = eventPublisher;
        this.transactionOperations = transactionOperations;
        this.virtualExecutor = virtualExecutor;
        this.sendSemaphore = new Semaphore(Math.max(1, properties.maxConcurrentSends()));
    }

    public boolean isEnabled() {
        return properties.enabled();
    }

    public void acquireEmailResendLock(String normalizedEmail) {
        outboxRepository.acquireEmailResendLock(normalizedEmail);
    }

    public boolean existsRecentResendForShiftAndEmail(
            UUID shiftId,
            String normalizedEmail,
            OffsetDateTime since
    ) {
        return outboxRepository.existsRecentResendForShiftAndEmail(shiftId, normalizedEmail, since);
    }

    public int countRecentResendsForEmail(String normalizedEmail, OffsetDateTime since) {
        return outboxRepository.countRecentResendsForEmail(normalizedEmail, since);
    }

    public void queueManagementLinkResend(
            List<ShiftSignup> signups,
            Map<UUID, String> rawTokensBySignupId,
            OffsetDateTime expiresAt
    ) {
        if (!properties.enabled() || signups.isEmpty()) {
            return;
        }
        Shift primaryShift = Objects.requireNonNull(signups.getFirst().shift(), "Signup shift is required.");
        EmailMessage message = templateRenderer.renderManagementLinkResend(signups, rawTokensBySignupId, expiresAt);
        queueEmail(NotificationEventType.MANAGEMENT_LINK_RESEND, null, primaryShift.id(), null, message);
    }

    public void queueBookingConfirmation(ShiftSignup signup, @Nullable String rawManagementToken) {
        if (!properties.enabled()) {
            return;
        }
        String manageUrl = rawManagementToken != null && !rawManagementToken.isBlank()
                ? properties.buildManageUrl(rawManagementToken)
                : null;
        EmailMessage message = templateRenderer.renderBookingConfirmation(signup, manageUrl);
        String dedupeKey = signup.id() != null ? "BOOKING_CONFIRMED:" + signup.id() : null;
        queueEmail(NotificationEventType.BOOKING_CONFIRMED, signup.id(), dedupeKey, message);
    }

    public void queueBookingCancellation(ShiftSignup signup) {
        if (!properties.enabled()) {
            return;
        }
        EmailMessage message = templateRenderer.renderBookingCancellation(signup);
        String dedupeKey = signup.id() != null ? "BOOKING_CANCELLED:" + signup.id() : null;
        queueEmail(NotificationEventType.BOOKING_CANCELLED, signup.id(), dedupeKey, message);
    }

    public boolean queueShiftReminder(UpcomingShiftReminder reminder) {
        if (!properties.enabled()) {
            return false;
        }
        Objects.requireNonNull(reminder, "Shift reminder is required.");
        EmailMessage message = templateRenderer.renderShiftReminder(reminder);
        String dedupeKey = reminder.signupId() != null && reminder.startTime() != null
                ? "SHIFT_REMINDER:" + reminder.signupId() + ":" + reminder.startTime().toEpochSecond()
                : null;
        return queueEmail(NotificationEventType.SHIFT_REMINDER, reminder.signupId(), dedupeKey, message).isPresent();
    }

    public void queueOrganizerSignupAlerts(ShiftSignup signup) {
        if (!properties.enabled()) {
            return;
        }
        Objects.requireNonNull(signup, "Signup is required.");
        Shift shift = Objects.requireNonNull(signup.shift(), "Signup shift is required.");
        Project project = Objects.requireNonNull(shift.project(), "Shift project is required.");
        UUID orgId = project.organization() != null ? project.organization().id() : null;
        List<String> recipients = recipientRepository.findOrganizerAndSponsorEmails(project.id(), orgId);
        queueBatch(
                NotificationEventType.ORGANIZER_SIGNUP_ALERT,
                signup.id(),
                recipients,
                email -> signup.id() != null
                        ? "ORGANIZER_SIGNUP_ALERT:" + signup.id() + ":" + email.toLowerCase(Locale.ROOT)
                        : null,
                email -> templateRenderer.renderOrganizerSignupAlert(email, signup)
        );
    }

    public void queueProjectCancellationNotices(Project project, @Nullable String customMessage) {
        if (!properties.enabled()) {
            return;
        }
        Objects.requireNonNull(project, PROJECT_REQUIRED);
        UUID orgId = project.organization() != null ? project.organization().id() : null;
        List<String> volunteerEmails = recipientRepository.findProjectVolunteerEmails(project.id());
        List<String> organizerEmails = recipientRepository.findOrganizerAndSponsorEmails(project.id(), orgId);
        List<String> recipients = distinctRecipients(Stream.concat(volunteerEmails.stream(), organizerEmails.stream()));
        queueBatch(
                NotificationEventType.PROJECT_CANCELLED,
                null,
                recipients,
                email -> project.id() != null
                        ? "PROJECT_CANCELLED:" + project.id() + ":" + email.toLowerCase(Locale.ROOT)
                        : null,
                email -> templateRenderer.renderProjectCancellation(email, project, customMessage)
        );
    }

    public void queueActiveProjectRejectionNotices(
            Project project,
            @Nullable String rejectionReason,
            @Nullable List<String> affectedVolunteerEmails
    ) {
        if (!properties.enabled()) {
            return;
        }
        Objects.requireNonNull(project, PROJECT_REQUIRED);
        UUID orgId = project.organization() != null ? project.organization().id() : null;
        List<String> organizerEmails = distinctValidEmails(
                recipientRepository.findOrganizerAndSponsorEmails(project.id(), orgId).stream()
        );
        Set<String> organizerLower = organizerEmails.stream()
                .map(email -> email.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        Stream<String> volunteerStream = affectedVolunteerEmails != null
                ? affectedVolunteerEmails.stream()
                : Stream.empty();
        List<String> volunteerOnlyEmails = distinctValidEmails(volunteerStream).stream()
                .filter(email -> !organizerLower.contains(email.toLowerCase(Locale.ROOT)))
                .toList();

        UUID eventId = UUID.randomUUID();
        UnaryOperator<String> dedupeKeyFn = email -> project.id() != null
                ? "PROJECT_CANCELLED:" + project.id() + ":REJECTED:" + eventId + ":" + email.toLowerCase(Locale.ROOT)
                : null;

        queueBatch(
                NotificationEventType.PROJECT_CANCELLED,
                null,
                organizerEmails,
                dedupeKeyFn,
                email -> templateRenderer.renderProjectCancellation(email, project, rejectionReason, "Rejection reason:")
        );
        queueBatch(
                NotificationEventType.PROJECT_CANCELLED,
                null,
                volunteerOnlyEmails,
                dedupeKeyFn,
                email -> templateRenderer.renderProjectCancellation(
                        email,
                        project,
                        "This project is no longer available and your upcoming signup has been cancelled.",
                        "Update from Volunteer Monster:"
                )
        );
    }

    public void queueReviewAssignmentNotices(
            Project project,
            AdministrativeRegion region,
            boolean reassigned
    ) {
        queueReviewAssignmentNotices(project, region, reassigned, null);
    }

    public void queueReviewAssignmentNotices(
            Project project,
            AdministrativeRegion region,
            boolean reassigned,
            @Nullable String dedupeToken
    ) {
        if (!properties.enabled()) {
            return;
        }
        Objects.requireNonNull(project, PROJECT_REQUIRED);
        Objects.requireNonNull(region, "Region is required.");
        boolean virtualProject = project.locations() == null || project.locations().isEmpty();
        List<String> recipients = virtualProject
                ? recipientRepository.findRegionDirectorEmails(region.id())
                : recipientRepository.findRegionReviewerEmails(region.id());
        String normalizedToken = Text.normalize(dedupeToken);
        String token = normalizedToken != null ? normalizedToken : UUID.randomUUID().toString();
        String regionName = Objects.requireNonNullElse(
                EmailTemplateRenderer.sanitizeHeaderText(region.name()),
                "Assigned Region"
        );
        queueBatch(
                NotificationEventType.REVIEW_ASSIGNED,
                null,
                recipients,
                email -> project.id() != null && region.id() != null
                        ? "REVIEW_ASSIGNED:"
                                + project.id()
                                + ":"
                                + region.id()
                                + ":"
                                + email.toLowerCase(Locale.ROOT)
                                + ":"
                                + token
                        : null,
                email -> templateRenderer.renderReviewAssignment(email, project, regionName, reassigned)
        );
    }

    public void queueHqReviewAssignmentNotices(Project project, boolean escalated) {
        queueHqReviewAssignmentNotices(project, escalated, null);
    }

    public void queueHqReviewAssignmentNotices(
            Project project,
            boolean escalated,
            @Nullable String dedupeToken
    ) {
        if (!properties.enabled()) {
            return;
        }
        Objects.requireNonNull(project, PROJECT_REQUIRED);
        List<String> recipients = recipientRepository.findGlobalAdminEmails();
        String normalizedToken = Text.normalize(dedupeToken);
        String token = normalizedToken != null ? normalizedToken : UUID.randomUUID().toString();
        queueBatch(
                NotificationEventType.REVIEW_ASSIGNED,
                null,
                recipients,
                email -> project.id() != null
                        ? "REVIEW_ASSIGNED:"
                                + project.id()
                                + ":HQ:"
                                + email.toLowerCase(Locale.ROOT)
                                + ":"
                                + token
                        : null,
                email -> templateRenderer.renderReviewAssignment(email, project, "HQ Review Queue", escalated)
        );
    }

    public void queueOrgEndorsementNotices(
            Organization organization,
            VerificationStatus previousStatus,
            VerificationStatus newStatus,
            @Nullable String reason
    ) {
        if (!properties.enabled()) {
            return;
        }
        Objects.requireNonNull(organization, "Organization is required.");
        Objects.requireNonNull(previousStatus, "Previous status is required.");
        Objects.requireNonNull(newStatus, "New status is required.");
        List<String> recipients = recipientRepository.findOrganizationAdminEmails(organization.id());
        UUID eventId = UUID.randomUUID();
        queueBatch(
                NotificationEventType.ORG_ENDORSEMENT_UPDATED,
                null,
                recipients,
                email -> organization.id() != null
                        ? "ORG_ENDORSEMENT_UPDATED:"
                                + organization.id()
                                + ":"
                                + previousStatus.name()
                                + ":"
                                + newStatus.name()
                                + ":"
                                + email.toLowerCase(Locale.ROOT)
                                + ":"
                                + eventId
                        : null,
                email -> templateRenderer.renderOrgEndorsementUpdate(email, organization, previousStatus, newStatus, reason)
        );
    }

    private void queueBatch(
            NotificationEventType eventType,
            @Nullable UUID signupId,
            List<String> recipients,
            UnaryOperator<String> dedupeKeyFn,
            Function<String, EmailMessage> messageFn
    ) {
        if (recipients.isEmpty()) {
            return;
        }
        recipients.forEach(email -> queueEmail(
                eventType,
                signupId,
                capDedupeKey(dedupeKeyFn.apply(email)),
                messageFn.apply(email)
        ));
    }

    private static List<String> distinctValidEmails(Stream<String> emails) {
        Map<String, String> uniqueByLower = new LinkedHashMap<>();
        emails.forEach(raw -> {
            String sanitized = EmailTemplateRenderer.sanitizeHeaderText(raw);
            if (raw != null && sanitized != null && sanitized.equals(raw.trim())) {
                uniqueByLower.putIfAbsent(sanitized.toLowerCase(Locale.ROOT), sanitized);
            }
        });
        return List.copyOf(uniqueByLower.values());
    }

    private static List<String> distinctRecipients(Stream<String> emails) {
        Map<String, String> uniqueByLower = new LinkedHashMap<>();
        emails.map(EmailTemplateRenderer::sanitizeHeaderText)
                .filter(Objects::nonNull)
                .forEach(email -> uniqueByLower.putIfAbsent(email.toLowerCase(Locale.ROOT), email));
        return List.copyOf(uniqueByLower.values());
    }

    @Nullable
    private static String capDedupeKey(@Nullable String rawKey) {
        if (rawKey == null || rawKey.length() <= MAX_DEDUPE_KEY_LENGTH) {
            return rawKey;
        }
        String hash = sha256Hex(rawKey);
        int prefixLength = MAX_DEDUPE_KEY_LENGTH - hash.length() - 1;
        return rawKey.substring(0, prefixLength) + ":" + hash;
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public Optional<UUID> queueEmail(
            NotificationEventType eventType,
            @Nullable UUID signupId,
            @Nullable String dedupeKey,
            EmailMessage message
    ) {
        return queueEmail(eventType, signupId, null, dedupeKey, message);
    }

    private Optional<UUID> queueEmail(
            NotificationEventType eventType,
            @Nullable UUID signupId,
            @Nullable UUID shiftId,
            @Nullable String dedupeKey,
            EmailMessage message
    ) {
        if (!properties.enabled()) {
            return Optional.empty();
        }
        Optional<UUID> insertedId = outboxRepository.insertIfAbsent(new NewNotificationOutbox(
                eventType,
                signupId,
                shiftId,
                dedupeKey,
                message,
                nowUtc()
        ));
        insertedId.ifPresent(id -> eventPublisher.publishEvent(new NotificationQueuedEvent(id)));
        return insertedId;
    }

    @TransactionalEventListener
    public void onNotificationQueued(NotificationQueuedEvent event) {
        if (!properties.enabled()) {
            return;
        }
        // Clear any inherited thread context on the virtual thread so the completed caller TX never leaks.
        virtualExecutor.execute(() -> PropagatedContext.empty().propagate(() -> {
            try {
                deliverOutboxItem(event.outboxId());
            } catch (Exception e) {
                LOG.error("Unexpected failure delivering outbox item {}: {}", event.outboxId(), e.getMessage(), e);
            }
        }));
    }

    public void deliverOutboxItem(UUID outboxId) {
        withSendPermit(
                () -> claimByIdInNewTx(outboxId).ifPresent(this::deliverClaimedItemWithPermit),
                () -> LOG.warn("Interrupted while waiting to claim outbox item {}.", outboxId)
        );
    }

    public void deliverClaimedItem(NotificationOutbox item) {
        withSendPermit(
                () -> deliverClaimedItemWithPermit(item),
                () -> recordFailureInNewTx(item, new IllegalStateException("Email send interrupted before completion."))
        );
    }

    private Optional<NotificationOutbox> claimByIdInNewTx(UUID outboxId) {
        return transactionOperations.execute(
                TransactionDefinition.of(Propagation.REQUIRES_NEW),
                status -> {
                    OffsetDateTime now = nowUtc();
                    return outboxRepository.claimById(
                            outboxId,
                            now,
                            now.plus(properties.leaseDuration()),
                            properties.maxAttempts()
                    );
                }
        );
    }

    private void withSendPermit(Runnable action, Runnable onInterrupted) {
        boolean acquired = false;
        boolean interrupted = false;
        try {
            sendSemaphore.acquire();
            acquired = true;
            action.run();
        } catch (InterruptedException _) {
            interrupted = true;
            onInterrupted.run();
        } finally {
            if (acquired) {
                sendSemaphore.release();
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void deliverClaimedItemWithPermit(NotificationOutbox item) {
        try {
            OffsetDateTime now = nowUtc();
            if (item.lockedUntil() == null || !item.lockedUntil().isAfter(now)) {
                LOG.warn("Skipping outbox notification {} because its processing lease expired at {}",
                        item.id(), item.lockedUntil());
                return;
            }
            EmailMessage message = resolveMessageForDelivery(item, now);
            if (message == null) {
                return;
            }
            emailSender.send(message);
            markSentInNewTx(item);
        } catch (Exception e) {
            LOG.warn("Failed sending outbox notification {} (attempt {}): {}",
                    item.id(), item.attemptCount() + 1, e.getMessage());
            recordFailureInNewTx(item, e);
        }
    }

    @Nullable
    private EmailMessage resolveMessageForDelivery(NotificationOutbox item, OffsetDateTime now) {
        if (item.eventType() == NotificationEventType.MANAGEMENT_LINK_RESEND) {
            if (!outboxRepository.isResendShiftEmailEligible(item.shiftId(), item.recipientEmail(), now)) {
                skipIneligibleResend(item, now);
                return null;
            }
            return buildStoredEmailMessage(item);
        }
        if (item.eventType() == NotificationEventType.BOOKING_CANCELLED) {
            if (item.signupId() != null && !outboxRepository.isBookingCancellationEligible(item.signupId())) {
                skipIneligibleCancellation(item, now);
                return null;
            }
            return buildStoredEmailMessage(item);
        }
        if (item.eventType() != NotificationEventType.SHIFT_REMINDER) {
            return buildStoredEmailMessage(item);
        }
        if (item.signupId() == null) {
            skipIneligibleReminder(item, now);
            return null;
        }
        Optional<UpcomingShiftReminder> freshReminder = shiftReminderRepository.findEligibleReminder(
                item.signupId(),
                now,
                now.plus(properties.reminderLeadTime())
        );
        if (freshReminder.isEmpty() || isSupersededReminderKey(item.dedupeKey(), freshReminder.get())) {
            skipIneligibleReminder(item, now);
            return null;
        }
        return templateRenderer.renderShiftReminder(freshReminder.get());
    }

    private static EmailMessage buildStoredEmailMessage(NotificationOutbox item) {
        return new EmailMessage(
                item.recipientEmail(),
                item.subject(),
                Objects.requireNonNullElse(item.bodyText(), ""),
                item.bodyHtml()
        );
    }

    private static boolean isSupersededReminderKey(@Nullable String dedupeKey, UpcomingShiftReminder reminder) {
        if (dedupeKey == null || reminder.startTime() == null) {
            return false;
        }
        String prefix = "SHIFT_REMINDER:" + reminder.signupId() + ":";
        if (!dedupeKey.startsWith(prefix)) {
            return false;
        }
        String suffix = dedupeKey.substring(prefix.length());
        try {
            long scheduledEpoch = Long.parseLong(suffix);
            return scheduledEpoch != reminder.startTime().toEpochSecond();
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private void skipIneligibleReminder(NotificationOutbox item, OffsetDateTime now) {
        LOG.info("Skipping shift reminder outbox item {} for signup {} because it is no longer eligible.",
                item.id(), item.signupId());
        markSkippedIneligibleInNewTx(item, now, "Skipped: signup is no longer eligible for reminder");
    }

    private void skipIneligibleResend(NotificationOutbox item, OffsetDateTime now) {
        LOG.info("Skipping management link resend outbox item {} for shift {} because it is no longer eligible.",
                item.id(), item.shiftId());
        markSkippedIneligibleInNewTx(item, now, "Skipped: signup is no longer eligible for management link resend");
    }

    private void skipIneligibleCancellation(NotificationOutbox item, OffsetDateTime now) {
        LOG.info("Skipping booking cancellation outbox item {} for signup {} because the user was soft-deleted.",
                item.id(), item.signupId());
        markSkippedIneligibleInNewTx(item, now, "Skipped: user was soft-deleted");
    }

    private void markSentInNewTx(NotificationOutbox item) {
        transactionOperations.execute(
                TransactionDefinition.of(Propagation.REQUIRES_NEW),
                status -> outboxRepository.markSent(item.id(), item.lockedUntil(), nowUtc())
        );
    }

    private void markSkippedIneligibleInNewTx(NotificationOutbox item, OffsetDateTime now, String reason) {
        transactionOperations.execute(
                TransactionDefinition.of(Propagation.REQUIRES_NEW),
                status -> outboxRepository.markFailed(
                        item.id(),
                        item.lockedUntil(),
                        item.attemptCount(),
                        now,
                        reason,
                        true
                )
        );
    }

    private void recordFailureInNewTx(NotificationOutbox item, Exception error) {
        int nextAttemptCount = item.attemptCount() + 1;
        boolean terminal = nextAttemptCount >= properties.maxAttempts();
        OffsetDateTime now = nowUtc();
        OffsetDateTime nextRetryAt = terminal ? now : now.plus(computeBackoff(nextAttemptCount));
        String errorSummary = formatError(error);
        try {
            transactionOperations.execute(
                    TransactionDefinition.of(Propagation.REQUIRES_NEW),
                    status -> outboxRepository.markFailed(
                            item.id(),
                            item.lockedUntil(),
                            nextAttemptCount,
                            nextRetryAt,
                            errorSummary,
                            terminal
                    )
            );
        } catch (Exception txEx) {
            LOG.error("Failed updating failure status for outbox item {}: {}", item.id(), txEx.getMessage(), txEx);
        }
    }

    static Duration computeBackoff(int attemptCount) {
        int exponent = Math.clamp(attemptCount - 1L, 0, 10);
        Duration backoff = BASE_BACKOFF.multipliedBy(1L << exponent);
        return backoff.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff;
    }

    private static String formatError(Exception error) {
        String message = error.getMessage() != null ? error.getMessage() : "";
        String summary = error.getClass().getSimpleName() + (message.isBlank() ? "" : ": " + message);
        return summary.length() <= MAX_ERROR_LENGTH ? summary : summary.substring(0, MAX_ERROR_LENGTH);
    }

    private static OffsetDateTime nowUtc() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }
}
