package lol.pbu.kaiju.notification;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.TransactionOperations;
import io.micronaut.transaction.annotation.TransactionalEventListener;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.domain.NotificationOutbox;
import lol.pbu.kaiju.domain.ShiftSignup;
import lol.pbu.kaiju.model.NotificationEventType;
import lol.pbu.kaiju.repository.NotificationOutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;

@Singleton
public class NotificationService {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationService.class);
    private static final Duration BASE_BACKOFF = Duration.ofSeconds(30);
    private static final Duration MAX_BACKOFF = Duration.ofHours(1);
    private static final int MAX_ERROR_LENGTH = 1000;

    private final NotificationProperties properties;
    private final NotificationOutboxRepository outboxRepository;
    private final EmailTemplateRenderer templateRenderer;
    private final EmailSender emailSender;
    private final ApplicationEventPublisher<NotificationQueuedEvent> eventPublisher;
    private final TransactionOperations<Connection> transactionOperations;
    private final ExecutorService virtualExecutor;
    private final Semaphore sendSemaphore;

    public NotificationService(
            NotificationProperties properties,
            NotificationOutboxRepository outboxRepository,
            EmailTemplateRenderer templateRenderer,
            EmailSender emailSender,
            ApplicationEventPublisher<NotificationQueuedEvent> eventPublisher,
            TransactionOperations<Connection> transactionOperations,
            @Named(TaskExecutors.VIRTUAL) ExecutorService virtualExecutor
    ) {
        this.properties = properties;
        this.outboxRepository = outboxRepository;
        this.templateRenderer = templateRenderer;
        this.emailSender = emailSender;
        this.eventPublisher = eventPublisher;
        this.transactionOperations = transactionOperations;
        this.virtualExecutor = virtualExecutor;
        this.sendSemaphore = new Semaphore(Math.max(1, properties.maxConcurrentSends()));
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

    public void queueEmail(
            NotificationEventType eventType,
            @Nullable UUID signupId,
            @Nullable String dedupeKey,
            EmailMessage message
    ) {
        if (!properties.enabled()) {
            return;
        }
        Optional<UUID> insertedId = outboxRepository.insertIfAbsent(
                eventType,
                signupId,
                dedupeKey,
                message.recipientEmail(),
                message.subject(),
                message.bodyText(),
                message.bodyHtml(),
                nowUtc()
        );
        insertedId.ifPresent(id -> eventPublisher.publishEvent(new NotificationQueuedEvent(id)));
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
        Optional<NotificationOutbox> claimed = transactionOperations.execute(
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
        claimed.ifPresent(this::deliverClaimedItem);
    }

    public void deliverClaimedItem(NotificationOutbox item) {
        boolean acquired = false;
        boolean interrupted = false;
        try {
            sendSemaphore.acquire();
            acquired = true;
            if (item.lockedUntil() == null || !item.lockedUntil().isAfter(nowUtc())) {
                LOG.warn("Skipping outbox notification {} because its processing lease expired at {}",
                        item.id(), item.lockedUntil());
                return;
            }
            EmailMessage message = new EmailMessage(
                    item.recipientEmail(),
                    item.subject(),
                    Objects.requireNonNullElse(item.bodyText(), ""),
                    item.bodyHtml()
            );
            emailSender.send(message);
            markSentInNewTx(item);
        } catch (InterruptedException _) {
            interrupted = true;
            recordFailureInNewTx(item, new IllegalStateException("Email send interrupted before completion."));
        } catch (Exception e) {
            LOG.warn("Failed sending outbox notification {} (attempt {}): {}",
                    item.id(), item.attemptCount() + 1, e.getMessage());
            recordFailureInNewTx(item, e);
        } finally {
            if (acquired) {
                sendSemaphore.release();
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void markSentInNewTx(NotificationOutbox item) {
        transactionOperations.execute(
                TransactionDefinition.of(Propagation.REQUIRES_NEW),
                status -> outboxRepository.markSent(item.id(), item.lockedUntil(), nowUtc())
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
        int exponent = Math.max(0, Math.min(attemptCount - 1, 10));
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
